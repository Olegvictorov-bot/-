package ru.metrolog.scanner.domain.ocr
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import ru.metrolog.scanner.ui.camera.CapturedFrame
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class AiVisionRecognition(
    val instrumentName: String,
    val modelType: String?,
    val serialNumber: String?,
    val stampCode: String?,
    val manufactureYear: Int?
)

class InstrumentClassifier(private val context: Context) {
    private val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    suspend fun classifyOffline(frames: List<CapturedFrame>, ocrLines: List<String>): String = withContext(Dispatchers.Default) {
        val fullText = ocrLines.joinToString(" ").uppercase(Locale("ru"))
        val labels = mutableListOf<String>()
        for (f in frames.take(2)) {
            val res = suspendCancellableCoroutine { c ->
                labeler.process(InputImage.fromFilePath(context, f.fileUri))
                    .addOnSuccessListener { list -> if (c.isActive) c.resume(list.map { it.text.lowercase() }) }
                    .addOnFailureListener { if (c.isActive) c.resume(emptyList()) }
            }
            labels.addAll(res)
        }
        detectCategory(fullText, labels)
    }

    private fun detectCategory(txt: String, labels: List<String>): String {
        val hasDial = labels.any { it in listOf("clock", "watch", "gauge", "wheel", "circle", "analog watch") }
        val hasCableOrMetal = labels.any { it in listOf("cable", "wire", "metal", "cylinder", "hardware", "tool", "electronic device") }
        return when {
            Regex("""(%RH|ВЛАЖН|ИВТМ|ИВА-6|TESTO\s*6)""").containsMatchIn(txt) -> "Термогигрометр"
            Regex("""(\bМПА\b|\bКПА\b|\bБАР\b|\bBAR\b|\bMPA\b|\bKPA\b|КГС/СМ|МП\d|ДМ\d|МТП)""").containsMatchIn(txt) ->
                if (hasDial) "Манометр показывающий" else "Датчик давления / манометр"
            Regex("""(М/С2|М/С²|MM/S|ММ/С|\bГЦ\b|\bHZ\b|ВИБР|АКСЕЛЕРОМЕТР|АР\d|ВК-\d)""").containsMatchIn(txt) ->
                "Датчик вибрации (вибропреобразователь)"
            Regex("""(°C|°F|ГРАД|ТСП|ТСМ|ТХА|ТХК|ТЕРМО|TESTO\s*1|TESTO\s*9)""").containsMatchIn(txt) ->
                "Датчик температуры / термометр"
            Regex("""(М3/Ч|М³/Ч|СГБМ|СГМ|СГД|ВК-G|ГАЗ|РАСХОД)""").containsMatchIn(txt) ->
                "Счётчик газа / расходомер"
            hasDial -> "Манометр / стрелочный прибор"
            hasCableOrMetal -> "Промышленный датчик (уточните вид)"
            else -> "Средство измерений"
        }
    }

    suspend fun recognizeWithGeminiApi(apiKey: String, frames: List<CapturedFrame>): AiVisionRecognition? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || frames.isEmpty()) return@withContext null
        val parts = JSONArray().apply {
            put(JSONObject().put("text", """
Ты — эксперт-метролог. Анализируй только данные, которые явно видны на фотошильдике или документе.
Не путай поля друг с другом.
- name: общее наименование прибора на русском языке (например «Манометр», «Термогигрометр»), не номер и не модель.
- model: только модификация/тип/модель после слов «Модель», «Тип», «Модификация» или однозначно обозначенная на шильдике. Не копируй заводской номер, номер ГРСИ и год.
- serial: только заводской/серийный номер после «Зав. №», «Серийный №», «Serial №», «S/N» или однозначно помеченный номером. Сохрани буквы, дефисы, косые черты и дробь. Не бери номер ГРСИ, документальный номер, штамп и год.
- stamp: только код поверительного клейма/штампа, явно относящийся к клейму поверки. Не путай с заводским номером и номером документа; если не виден — пустая строка.
- year: год изготовления или выпуска только если написан явно рядом с словом «год», «г.в.», «выпуск» или однозначно; иначе пусто.
Если поле не видно явно — укажи пустую строку. Ответь ТОЛЬКО валидным JSON без markdown:
{"name":"...", "model":"...", "serial":"...", "stamp":"...", "year":"..."}
""".trimIndent()))
            frames.take(2).forEach { f ->
                BitmapFactory.decodeFile(f.filePath)?.let { bmp ->
                    val baos = ByteArrayOutputStream()
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, baos)
                    bmp.recycle()
                    val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
                }
            }
        }
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts))).toString()
        val cleanKey = apiKey.trim()
        val models = listOf("gemini-flash-latest", "gemini-3.5-flash-lite")
        var lastError = "Vision AI: модель недоступна"
        for (model in models) {
            val reqBuilder = Request.Builder().post(body.toRequestBody("application/json".toMediaType()))
            if (cleanKey.startsWith("AQ.")) {
                reqBuilder
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .header("X-goog-api-key", cleanKey)
            } else {
                reqBuilder.url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$cleanKey")
            }
            val req = reqBuilder.build()
            val resp = http.newCall(req).execute()
            val raw = resp.body?.string().orEmpty()
            if (resp.isSuccessful) {
                val text = JSONObject(raw).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                val cleaned = text.replace("```json", "", ignoreCase = true).replace("```", "").trim()
                val start = cleaned.indexOf('{'); val end = cleaned.lastIndexOf('}')
                if (start < 0 || end <= start) throw Exception("ИИ вернул ответ не в формате JSON")
                val json = JSONObject(cleaned.substring(start, end + 1))
                val name = normalizeName(json.optString("name"))
                val model = normalizeModel(json.optString("model"))
                val serial = normalizeSerial(json.optString("serial"))
                val stamp = normalizeStamp(json.optString("stamp"))
                val year = json.optString("year").trim().takeIf { it.matches(Regex("""(?:19|20)\d{2}""")) }?.toIntOrNull()
                return@withContext AiVisionRecognition(
                    instrumentName = name.ifBlank { "Средство измерений" },
                    modelType = model?.takeIf { it.isNotBlank() },
                    serialNumber = serial?.takeIf { it.isNotBlank() },
                    stampCode = stamp,
                    manufactureYear = year
                )
            }
            val msg = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }.getOrElse { "HTTP ${resp.code}" }
            lastError = when (resp.code) {
                400 -> "Gemini отклонил запрос: проверьте формат ключа и доступ к Gemini API"
                401, 403 -> "Gemini API key недействителен или доступ запрещён"
                404 -> "$model: $msg"
                429 -> "Превышен лимит запросов Gemini API"
                else -> "$model: $msg"
            }
            if (resp.code !in setOf(404, 429, 500, 502, 503, 504)) break
        }
        throw Exception(lastError)
    }

    private fun normalizeName(value: String): String =
        value.trim()
            .replace(Regex("""^(вид\s+си|наименование|name)\s*[:\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .take(80)

    private fun normalizeModel(value: String): String? =
        value.trim()
            .replace(Regex("""^(модель|модификация|тип|model|mod(?:elification)?|type)\s*[:\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .take(40)
            .takeIf { it.isNotBlank() && it.count { c -> c.isDigit() } >= 0 && it.none { c -> c == '\n' } }

    private fun normalizeSerial(value: String): String? {
        val clean = value.trim()
            .uppercase(Locale("ru"))
            .replace(Regex("""^(заводской\s*номер|заводской\s*№|зав\.?\s*№|серийный\s*номер|серийный\s*№|serial\s*(?:number)?|s/?n)\s*[:#№\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), "")
            .replace(Regex("""[^A-ZА-Я0-9\/\-_ .]"""), "")
            .trim()
        if (clean.length !in 4..30) return null
        if (clean.matches(Regex("""(?:19|20)\d{2}"""))) return null
        val digits = clean.count { it.isDigit() }
        return clean.takeIf { digits >= 2 }
    }

    private fun normalizeStamp(value: String): String? {
        val clean = value.trim()
            .uppercase(Locale("ru"))
            .replace(Regex("""^(клеймо|поверительное\s+клеймо|штамп)\s*[:#№\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), "")
            .replace(Regex("""[^A-ZА-Я0-9\/\-_]"""), "")
        return clean.takeIf { it.length in 2..4 }
    }

    fun close() = labeler.close()
}
