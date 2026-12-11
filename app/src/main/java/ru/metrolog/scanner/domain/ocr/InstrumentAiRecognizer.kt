package ru.metrolog.scanner.domain.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import ru.metrolog.scanner.ui.camera.CapturedFrame
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import ru.metrolog.scanner.ui.camera.shortTitle

data class AiVisionRecognition(
    val instrumentName: String,
    val modelType: String?,
    val serialNumber: String?,
    val stampCode: String?,
    val manufactureYear: Int?
)

class InstrumentAiRecognizer {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private suspend fun executeWithRetry(request: Request): Response {
        var lastError: IOException? = null
        repeat(3) { attempt ->
            try {
                return http.newCall(request).execute()
            } catch (error: IOException) {
                lastError = error
                if (attempt < 2) delay(800L * (attempt + 1))
            }
        }
        throw IllegalStateException(
            "YandexGPT закрывает соединение после нескольких попыток. Проверьте интернет-соединение.",
            lastError
        )
    }

    suspend fun recognize(
        apiKey: String,
        folderId: String,
        frames: List<CapturedFrame>
    ): AiVisionRecognition? = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || folderId.isBlank() || frames.isEmpty()) return@withContext null

        val content = JSONArray()
        frames.take(3).forEach { frame ->
            val bitmap = BitmapFactory.decodeFile(frame.filePath)
                ?: throw IllegalStateException("Не удалось открыть фото: ${frame.angleType.shortTitle()}")
            val jpeg = ByteArrayOutputStream().use { output ->
                try {
                    val scale = (1200f / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
                    val prepared = if (scale < 1f) {
                        val matrix = Matrix().apply {
                            postScale(scale, scale)
                        }
                        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                    } else {
                        bitmap
                    }
                    val compressed = try {
                        prepared.compress(Bitmap.CompressFormat.JPEG, 75, output)
                    } finally {
                        if (prepared !== bitmap) prepared.recycle()
                    }
                    if (!compressed) {
                        throw IllegalStateException("Не удалось подготовить фото для ИИ")
                    }
                    output.toByteArray()
                } finally {
                    bitmap.recycle()
                }
            }
            val imageData = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            content.put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageData"))
            )
        }
        content.put(JSONObject().put("type", "text").put("text", recognitionPrompt))

        val body = JSONObject()
            .put("modelUri", "gpt://${folderId.trim()}/yandexgpt-vision-lite/latest")
            .put("completionOptions", JSONObject().put("temperature", 0.1).put("maxTokens", "512"))
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", content)
                )
            )
            .toString()

        val request = Request.Builder()
            .url("https://llm.api.cloud.yandex.net/foundationModels/v1/completion")
            .header("Authorization", "Api-Key ${apiKey.trim()}")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

        executeWithRetry(request).use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching {
                    JSONObject(raw).getJSONObject("error").getString("message")
                }.getOrNull()
                val message = when (response.code) {
                    401, 403 -> "Проверьте API-ключ и права доступа к Yandex Cloud"
                    404 -> "Модель YandexGPT Vision или Folder ID не найдены"
                    429 -> "Превышен лимит запросов Yandex Cloud"
                    else -> detail ?: "HTTP ${response.code}"
                }
                throw IllegalStateException("Ошибка YandexGPT: $message")
            }

            val text = JSONObject(raw)
                .getJSONObject("result")
                .getJSONArray("alternatives")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("text")
            parseRecognition(text)
        }
    }

    private fun parseRecognition(text: String): AiVisionRecognition {
        val cleaned = text.replace("```json", "", ignoreCase = true)
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw IllegalStateException("ИИ вернул ответ не в формате JSON")
        }
        val json = JSONObject(cleaned.substring(start, end + 1))
        val name = normalizeName(json.optString("name"))
        val model = normalizeModel(json.optString("model"))
        val serial = normalizeSerial(json.optString("serial"))
        val stamp = normalizeStamp(json.optString("stamp"))
        val year = json.optString("year")
            .trim()
            .takeIf { it.matches(Regex("""(?:19|20)\d{2}""")) }
            ?.toIntOrNull()
        return AiVisionRecognition(
            instrumentName = name.ifBlank { "Средство измерений" },
            modelType = model,
            serialNumber = serial,
            stampCode = stamp,
            manufactureYear = year
        )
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
            .takeIf { it.isNotBlank() && '\n' !in it }

    private fun normalizeSerial(value: String): String? {
        val clean = value.trim()
            .uppercase(Locale("ru"))
            .replace(Regex("""^(заводской\s*номер|заводской\s*№|зав\.?\s*№|серийный\s*номер|серийный\s*№|serial\s*(?:number)?|s/?n)\s*[:#№\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), "")
            .replace(Regex("""[^A-ZА-Я0-9\/\-_ .]"""), "")
            .trim()
        if (clean.length !in 4..30) return null
        if (clean.matches(Regex("""(?:19|20)\d{2}"""))) return null
        return clean.takeIf { it.count(Char::isDigit) >= 2 }
    }

    private fun normalizeStamp(value: String): String? {
        val clean = value.trim()
            .uppercase(Locale("ru"))
            .replace(Regex("""^(клеймо|поверительное\s+клеймо|штамп)\s*[:#№\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), "")
            .replace(Regex("""[^A-ZА-Я0-9\/\-_]"""), "")
        return clean.takeIf { it.length in 2..4 }
    }

    private val recognitionPrompt = """
Ты — эксперт-метролог. Анализируй только данные, которые явно видны на фотографиях шильдика или документа. Не путай поля друг с другом.
- name: общее наименование прибора на русском языке, не номер и не модель.
- model: только явно обозначенная модификация/тип/модель. Не копируй заводской номер, номер ГРСИ и год.
- serial: только явно обозначенный заводской/серийный номер. Сохрани буквы, дефисы, косые черты и дробь. Не бери номер ГРСИ, документальный номер, штамп и год.
- stamp: только код поверительного клейма/штампа. Не путай с заводским номером и номером документа.
- year: год изготовления только если явно подписан как год изготовления, г.в. или выпуск.
Если поле не видно, укажи пустую строку. Ответь только валидным JSON без markdown:
{"name":"...", "model":"...", "serial":"...", "stamp":"...", "year":"..."}
""".trimIndent()
}
