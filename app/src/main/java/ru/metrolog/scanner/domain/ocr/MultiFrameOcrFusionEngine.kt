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
        private val SERIAL_PREFIX_REGEX = Regex("""(?:зав\.?\s*№?|s/?n|serial|№)\s*[:\-]?\s*([A-ZА-Я0-9\-/]{4,16})""", RegexOption.IGNORE_CASE)
        private val STANDALONE_SERIAL_REGEX = Regex("""\b(?=(?:.*\d){4,})[A-ZА-Я0-9\-/]{5,15}\b""")
        private val MODEL_TYPE_REGEX = Regex("""\b([А-ЯA-Z]{2,6}[\-\s]?[А-ЯA-Z0-9]{1,5}(?:[.,\-/][А-ЯA-Z0-9]{1,4})?)\b""")
        private val STAMP_CODE_REGEX = Regex("""\b([А-ЯA-Z]{2,4})\b""")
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
                if (c.length >= 4) serials.add(RawMatch(c, ((f.lines.firstOrNull { it.text.contains(m.value, true) }?.confidence ?: 0.75f) + 0.25f) * sMult, f.photoId))
            }
            for (l in f.lines) {
                STANDALONE_SERIAL_REGEX.findAll(l.text).forEach { m ->
                    val c = normSerial(m.groupValues[0])
                    if (c.length >= 5 && !l.text.contains("ГОСТ", true)) serials.add(RawMatch(c, l.confidence * sMult, f.photoId))
                }
                val up = l.text.uppercase(Locale("ru"))
                if (!up.contains("ГОСТ") && !up.contains("ТУ ")) {
                    val mMult = if (isInstrument) 1.4f else 1.25f
                    MODEL_TYPE_REGEX.findAll(up).forEach { m ->
                        val cand = m.groupValues[1].trim()
                        if (cand.takeWhile { it.isLetter() } !in STOP_WORDS && cand.any { it.isDigit() }) models.add(RawMatch(cand, l.confidence * mMult, f.photoId))
                    }
                    YEAR_REGEX.find(l.text)?.groupValues?.get(1)?.toIntOrNull()?.let { years.add(it to l.confidence) }
                }
                val stMult = if (isInstrument) 1.3f else 1.4f
                STAMP_CODE_REGEX.findAll(up).forEach { m -> if (m.groupValues[1] !in STOP_WORDS) stamps.add(RawMatch(m.groupValues[1], l.confidence * stMult, f.photoId)) }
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
    private data class RawMatch(val value: String, val w: Float, val photoId: Long)
}
