package ru.metrolog.scanner.domain.ocr
import android.content.Context
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.*
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import ru.metrolog.scanner.ui.camera.CapturedFrame
import kotlin.coroutines.*
class MlKitOcrProcessor(private val context: Context) {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    suspend fun processFrames(frames: List<CapturedFrame>): List<FrameOcrResult> = withContext(Dispatchers.Default) {
        frames.map { f -> async { val txt = awaitText(InputImage.fromFilePath(context, f.fileUri)); FrameOcrResult(f.id, f.angleType, txt.textBlocks.flatMap { b -> b.lines.map { OcrTextLine(it.text, it.confidence ?: 0.8f) } }) } }.awaitAll()
    }
    private suspend fun awaitText(img: InputImage): Text = suspendCancellableCoroutine { c -> recognizer.process(img).addOnSuccessListener { if (c.isActive) c.resume(it) }.addOnFailureListener { if (c.isActive) c.resumeWithException(it) } }
    fun close() = recognizer.close()
}
