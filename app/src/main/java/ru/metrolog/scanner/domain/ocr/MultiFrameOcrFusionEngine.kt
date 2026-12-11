package ru.metrolog.scanner.domain.ocr
import ru.metrolog.scanner.data.local.entity.PhotoAngleType
import java.util.Locale

data class OcrTextLine(val text: String, val confidence: Float)
data class FrameOcrResult(val photoId: Long, val angleType: PhotoAngleType, val lines: List<OcrTextLine>)
data class FieldCandidate(val value: String, val score: Float, val sourcePhotoIds: List<Long>)
data class FusedInstrumentData(
    val modelType: FieldCandidate?, val modelAlternatives: List<FieldCandidate>,
    val serialNumber: FieldCandidate?, val serialAlternatives: List<FieldCandidate>,
    val stampCode: FieldCandidate?, val stampAlternatives: List<FieldCandidate>,
    val manufactureYear: Int?
)

class MultiFrameOcrFusionEngine {
    companion object {
        private val SERIAL_PREFIX_REGEX = Regex(
            """(?:заводск(?:ий|ой)|зав\.?|заводской\s*номер|серийный\s*номер|серийный\s*№|s/?n|serial(?:\s*number)?|№)\s*[:#№\-]?\s*([A-ZА-Я0-9][A-ZА-Я0-9\/\-_.]{3,29})""",
            RegexOption.IGNORE_CASE
        )
        private val STANDALONE_SERIAL_REGEX = Regex("""(?<![A-ZА-Я0-9])([A-ZА-Я0-9]{2,8}(?:[\/\-][A-ZА-Я0-9]{2,12}){0,2})(?![A-ZА-Я0-9])""")
        private val MODEL_LABEL_REGEX = Regex(
            """(?:модификация|модель|тип(?:\s+си)?|model|mod(?:ification)?|type)\s*[:\-]?\s*(.{2,40})""",
            RegexOption.IGNORE_CASE
        )
        private val STAMP_CODE_REGEX = Regex("""(?:клеймо|штамп|клейм|seal|stamp)\s*[:\-]?\s*([A-ZА-Я0-9]{2,8})""", RegexOption.IGNORE_CASE)
        private val STOP_WORDS = setOf("ГОСТ", "ТУ", "МПА", "КПА", "ПА", "КУБ", "МЕТР", "СДЕЛАНО", "РОССИЯ", "ДАТА", "ТИП", "ЗАВ", "КЛ", "КЛАСС", "IP", "MAX", "MIN", "QMAX", "QMIN", "DN", "PN", "SN", "NO", "ГЕРЦ", "ВОЛЬТ", "ММ", "ООО", "ЗАО", "ОАО", "ФБУ", "ЦСМ", "РФ", "QN", "ON", "QT", "BAR", "БАР", "M3", "М3", "МОД", "ТИП", "СЕРИЯ", "КГ", "ГРАД")
        private val YEAR_REGEX = Regex("""\b(19[89]\d|20[0-3]\d)\b""")
    }

    fun fuse(frames: List<FrameOcrResult>): FusedInstrumentData {
        if (frames.isEmpty()) return FusedInstrumentData(null, emptyList(), null, emptyList(), null, emptyList(), null)
        val serials = mutableListOf<RawMatch>(); val models = mutableListOf<RawMatch>(); val stamps = mutableListOf<RawMatch>(); val years = mutableListOf<Pair<Int, Float>>()
        for (f in frames) {
            val isInstrument = f.angleType != PhotoAngleType.PASSPORT
            val full = f.lines.joinToString("\n") { it.text }
            val sMult = if (isInstrument) 1.35f else 1.2f
            SERIAL_PREFIX_REGEX.findAll(full).forEach { m ->
                val c = normSerial(m.groupValues[1])
                val line = f.lines.firstOrNull { it.text.contains(m.value, true) }?.text.orEmpty()
                if (isPlausibleSerial(c) && !line.contains("ГРСИ", true) && !line.contains("ГОСТ", true)) {
                    serials.add(RawMatch(c, ((f.lines.firstOrNull { it.text.contains(m.value, true) }?.confidence ?: 0.75f) + 0.25f) * sMult, f.photoId))
                }
            }
            for (l in f.lines) {
                val up = l.text.uppercase(Locale("ru"))
                STANDALONE_SERIAL_REGEX.findAll(l.text).forEach { m ->
                    val c = normSerial(m.groupValues[0])
                    val serialAngle = f.angleType == PhotoAngleType.SERIAL_NUMBER
                    if (isPlausibleSerial(c) && (serialAngle || isSerialContext(l.text, up))) {
                        val angleBoost = if (serialAngle) 1.25f else 1f
                        serials.add(RawMatch(c, l.confidence * sMult * 0.9f * angleBoost, f.photoId))
                    }
                }
                if (!up.contains("ГОСТ") && !up.contains("ТУ ")) {
                    val mMult = if (isInstrument) 1.4f else 1.25f
                    MODEL_LABEL_REGEX.findAll(up).forEach { m ->
                        val cand = cleanModel(m.groupValues[1])
                        if (cand.isNotBlank() && cand.any { it.isLetter() } && !isPlausibleSerial(cand)) {
                            models.add(RawMatch(cand, l.confidence * mMult, f.photoId))
                        }
                    }
                    YEAR_REGEX.find(l.text)?.groupValues?.get(1)?.toIntOrNull()?.let { years.add(it to l.confidence) }
                }
                val stMult = if (isInstrument) 1.3f else 1.4f
                STAMP_CODE_REGEX.findAll(l.text).forEach { m ->
                    val cand = m.groupValues[1].uppercase(Locale("ru"))
                    if (cand.length in 2..8 && cand !in STOP_WORDS) stamps.add(RawMatch(cand, l.confidence * stMult, f.photoId))
                }
            }
        }
        val rS = rank(serials); val rM = rank(models); val rSt = rank(stamps)
        return FusedInstrumentData(rM.firstOrNull(), rM.drop(1), rS.firstOrNull(), rS.drop(1), rSt.firstOrNull(), rSt.drop(1), years.groupBy({ it.first }, { it.second }).maxByOrNull { it.value.sum() }?.key)
    }

    private fun rank(raw: List<RawMatch>) = raw.groupBy { it.value }.map { (v, g) ->
        val ids = g.map { it.photoId }.distinct()
        FieldCandidate(v, (g.maxOf { it.w } * (1f + (ids.size - 1) * 0.15f)).coerceAtMost(1f), ids)
    }.sortedByDescending { it.score }

    private fun normSerial(s: String): String {
        val t = s.trim().uppercase(Locale.ROOT)
        return if (t.count { it.isDigit() }.toFloat() / t.length >= 0.7f) t.replace('O', '0').replace('О', '0').replace('I', '1').replace('З', '3') else t
    }

    private fun isPlausibleSerial(value: String): Boolean {
        if (value.length !in 4..30) return false
        if (value.matches(Regex("""(?:19|20)\d{2}"""))) return false
        val digits = value.count { it.isDigit() }
        val letters = value.count { it.isLetter() }
        return digits >= 2 && (letters <= 20)
    }

    private fun isSerialContext(line: String, upper: String): Boolean =
        upper.contains("ЗАВ") ||
            upper.contains("S/N") ||
            upper.contains("SERIAL") ||
            upper.contains("СЕРИЙ") ||
            Regex("""№\s*[A-ZА-Я0-9]""", RegexOption.IGNORE_CASE).containsMatchIn(line)

    private fun cleanModel(raw: String): String =
        raw.trim()
            .trimStart(':', '-', '#')
            .takeWhile { it != '\n' }
            .replace(Regex("""\s{2,}"""), " ")
            .replace(Regex("""[.;,]+$"""), "")
            .take(40)
            .trim()
            .uppercase(Locale("ru"))
    private data class RawMatch(val value: String, val w: Float, val photoId: Long)
}
