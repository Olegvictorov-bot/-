package ru.metrolog.scanner.domain.ocr
import android.content.Context
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.*
import ru.metrolog.scanner.ui.camera.CapturedFrame
import kotlin.coroutines.resume
data class BarcodeScanResult(val arshinVriId: String?, val stickerNumber: String?, val rawPayload: String)
class BarcodeScannerProcessor(private val context: Context) {
    private val scanner = BarcodeScanning.getClient()
    private val urlRegex = Regex("""fgis\.gost\.ru/fundmetrology/cm/results/([0-9\-]+)""", RegexOption.IGNORE_CASE)
    suspend fun scanFrames(frames: List<CapturedFrame>): BarcodeScanResult? = withContext(Dispatchers.Default) {
        for (f in frames) {
            for (b in awaitCodes(InputImage.fromFilePath(context, f.fileUri))) {
                val raw = b.rawValue?.trim() ?: continue
                urlRegex.find(raw)?.let { return@withContext BarcodeScanResult(it.groupValues[1], null, raw) }
                if (raw.length in 6..24 && raw.all { it.isLetterOrDigit() || it == '-' }) return@withContext BarcodeScanResult(null, raw, raw)
            }
        }; null
    }
    private suspend fun awaitCodes(img: InputImage): List<Barcode> = suspendCancellableCoroutine { c -> scanner.process(img).addOnSuccessListener { if (c.isActive) c.resume(it) }.addOnFailureListener { if (c.isActive) c.resume(emptyList()) } }
    fun close() = scanner.close()
}
