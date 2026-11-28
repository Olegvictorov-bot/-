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

data class AiVisionRecognition(val instrumentName: String, val modelType: String?, val serialNumber: String?, val manufactureYear: Int?)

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
            put(JSONObject().put("text", "Ты эксперт-метролог. Определи по фото средство измерений. Ответь СТРОГО валидным JSON без markdown: {\"name\":\"вид прибора по-русски\",\"model\":\"тип/модель с шильдика или пусто\",\"serial\":\"полный заводской номер включая дробь или пусто\",\"year\":\"год выпуска 4 цифры или пусто\"}"))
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
            val models = listOf("gemini-2.5-flash", "gemini-2.0-flash")
            var lastError = "Vision AI: модель недоступна"
            for (model in models) {
                val reqBuilder = Request.Builder().post(body.toRequestBody("application/json".toMediaType()))
                if (cleanKey.startsWith("AQ.")) {
                    reqBuilder
                        .url("https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$cleanKey")
                        .header("x-goog-api-key", cleanKey)
                } else {
                    reqBuilder.url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$cleanKey")
                }
                val req = reqBuilder.build()
            val resp = http.newCall(req).execute()
            val raw = resp.body?.string().orEmpty()
            if (resp.isSuccessful) {
                val text = JSONObject(raw).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                    .replace("```json", "").replace("```", "").trim()
                val json = JSONObject(text)
                return@withContext AiVisionRecognition(
                    instrumentName = json.optString("name").ifBlank { "Средство измерений" },
                    modelType = json.optString("model").takeIf { it.isNotBlank() },
                    serialNumber = json.optString("serial").takeIf { it.isNotBlank() },
                    manufactureYear = json.optString("year").toIntOrNull()
                )
            }
            val msg = runCatching { JSONObject(raw).getJSONObject("error").getString("message") }.getOrElse { "HTTP ${resp.code}" }
            lastError = "$model: $msg"
            if (resp.code != 404) break
        }
        throw Exception(lastError)
    }
    fun close() = labeler.close()
}
