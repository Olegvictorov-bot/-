package ru.metrolog.scanner.domain.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.metrolog.scanner.ui.camera.CapturedFrame
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class MlKitOcrProcessor(private val context: Context) {
    private val api = TessBaseAPI()

    suspend fun processFrames(frames: List<CapturedFrame>): List<FrameOcrResult> = withContext(Dispatchers.Default) {
        ensureLanguages()
        val dataPath = File(context.filesDir, "tesseract").absolutePath
        if (!api.init(dataPath, "rus+eng")) {
            throw IllegalStateException("Не удалось инициализировать Tesseract OCR")
        }

        frames.mapNotNull { frame ->
            val bitmap = BitmapFactory.decodeFile(frame.filePath) ?: return@mapNotNull null
            val prepared = prepareBitmap(bitmap)
            try {
                api.setImage(prepared)
                val text = api.utF8Text.orEmpty()
                val lines = text.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .map { OcrTextLine(it, 0.85f) }
                    .toList()
                FrameOcrResult(frame.id, frame.angleType, lines)
            } finally {
                if (prepared !== bitmap) prepared.recycle()
                bitmap.recycle()
            }
        }
    }

    private fun prepareBitmap(source: Bitmap): Bitmap {
        val maxSide = 2200
        val scale = minOf(1.0f, maxSide.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
        val scaled = if (scale < 1.0f) Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
            true
        ) else source

        val grayscale = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(grayscale)
        val paint = android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })
            isFilterBitmap = true
        }
        canvas.drawBitmap(scaled, 0f, 0f, paint)

        val pixels = IntArray(grayscale.width * grayscale.height)
        grayscale.getPixels(pixels, 0, grayscale.width, 0, 0, grayscale.width, grayscale.height)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xff
            val g = (c shr 8) and 0xff
            val b = c and 0xff
            val gray = (r * 299 + g * 587 + b * 114) / 1000
            val contrast = ((gray - 128) * 1.35f + 128).toInt().coerceIn(0, 255)
            pixels[i] = (0xff shl 24) or (contrast shl 16) or (contrast shl 8) or contrast
        }
        grayscale.setPixels(pixels, 0, grayscale.width, 0, 0, grayscale.width, grayscale.height)

        if (scaled !== source) scaled.recycle()
        return grayscale
    }

    private fun ensureLanguages() {
        val tessData = File(context.filesDir, "tesseract/tessdata")
        tessData.mkdirs()
        downloadLanguage("eng", tessData)
        downloadLanguage("rus", tessData)
    }

    private fun downloadLanguage(language: String, tessData: File) {
        val destination = File(tessData, "$language.traineddata")
        if (destination.isFile && destination.length() > 100_000) return

        val urls = listOf(
            "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/$language.traineddata",
            "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/$language.traineddata"
        )
        for (url in urls) {
            try {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 20_000
                connection.readTimeout = 60_000
                connection.instanceFollowRedirects = true
                if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                    val temp = File(tessData, "$language.traineddata.tmp")
                    connection.inputStream.use { input ->
                        FileOutputStream(temp).use { output -> input.copyTo(output) }
                    }
                    if (temp.length() > 100_000) {
                        temp.renameTo(destination)
                        connection.disconnect()
                        return
                    }
                    temp.delete()
                }
                connection.disconnect()
            } catch (_: Exception) {
                // Try the next source.
            }
        }
        if (!destination.isFile) throw IllegalStateException("Не удалось загрузить языковые данные Tesseract: $language")
    }

    fun close() {
        api.recycle()
    }
}
