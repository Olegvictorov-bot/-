package ru.metrolog.scanner.ui.camera
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.view.ViewGroup
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import ru.metrolog.scanner.data.local.entity.PhotoAngleType
import java.io.*
import java.util.concurrent.TimeUnit

data class CapturedFrame(val id: Long = System.nanoTime(), val fileUri: Uri, val filePath: String, val angleType: PhotoAngleType)
fun PhotoAngleType.shortTitle(): String = when (this) {
    PhotoAngleType.NAMEPLATE -> "Шильдик"
    PhotoAngleType.SERIAL_NUMBER -> "Заводской номер"
    PhotoAngleType.SEAL_STAMP -> "Клеймо"
    PhotoAngleType.PASSPORT -> "Документ"
    PhotoAngleType.OVERVIEW -> "Фото СИ"
}

@Composable
fun SerialCameraScreen(onBack: () -> Unit, onFinishSeries: (List<CapturedFrame>) -> Unit) {
    val context = LocalContext.current; val lifecycleOwner = LocalLifecycleOwner.current
    val capturedFrames = remember { mutableStateListOf<CapturedFrame>() }
    var selectedAngle by remember { mutableStateOf(PhotoAngleType.NAMEPLATE) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }; var cameraInfo by remember { mutableStateOf<CameraInfo?>(null) }
    var isTorchEnabled by remember { mutableStateOf(false) }; var isZoom2x by remember { mutableStateOf(false) }; var isCapturing by remember { mutableStateOf(false) }; var focusPoint by remember { mutableStateOf<Offset?>(null) }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
    val previewView = remember { PreviewView(context).apply { layoutParams = ViewGroup.LayoutParams(-1, -1); scaleType = PreviewView.ScaleType.FILL_CENTER } }
    LaunchedEffect(Unit) { val provider = ProcessCameraProvider.getInstance(context).get(); val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }; runCatching { provider.unbindAll(); val cam = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture); cameraControl = cam.cameraControl; cameraInfo = cam.cameraInfo } }
    LaunchedEffect(focusPoint) { if (focusPoint != null) { delay(1200); focusPoint = null } }
    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { offset -> focusPoint = offset; val pt = previewView.meteringPointFactory.createPoint(offset.x, offset.y); cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(pt, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).setAutoCancelDuration(3, TimeUnit.SECONDS).build()) } })
        focusPoint?.let { pt -> Box(modifier = Modifier.offset(x = (pt.x / context.resources.displayMetrics.density).dp - 32.dp, y = (pt.y / context.resources.displayMetrics.density).dp - 32.dp).size(64.dp).border(2.dp, Color(0xFFFFD600), CircleShape)) }
        Box(modifier = Modifier.align(Alignment.Center).padding(bottom = 110.dp).fillMaxWidth(0.84f).height(190.dp).border(1.5.dp, Color.White.copy(alpha = 0.65f), RoundedCornerShape(16.dp))) {
            val hint = when (selectedAngle) {
                PhotoAngleType.PASSPORT -> "Снимите паспорт, формуляр или свидетельство"
                PhotoAngleType.SERIAL_NUMBER -> "Крупно снимите заводской номер"
                PhotoAngleType.SEAL_STAMP -> "Крупно снимите клеймо или штамп"
                PhotoAngleType.NAMEPLATE -> "Снимите наименование, модель и тип на шильдике"
                PhotoAngleType.OVERVIEW -> "Снимите прибор целиком"
            }
            Text(hint, color = Color.White, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Row(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(onClick = { isZoom2x = !isZoom2x; cameraControl?.setZoomRatio(if (isZoom2x) 2f.coerceAtMost(cameraInfo?.zoomState?.value?.maxZoomRatio ?: 2f) else 1f) }, shape = CircleShape, color = if (isZoom2x) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.5f)) { Text(if (isZoom2x) "2.0x" else "1.0x", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
                IconButton(onClick = { isTorchEnabled = !isTorchEnabled; cameraControl?.enableTorch(isTorchEnabled) }, modifier = Modifier.background(if (isTorchEnabled) Color(0xFFFFB300) else Color.Black.copy(alpha = 0.5f), CircleShape)) { Icon(if (isTorchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff, null, tint = if (isTorchEnabled) Color.Black else Color.White) }
            }
        }
        Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.78f)).navigationBarsPadding().padding(top = 10.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(modifier = Modifier.padding(horizontal = 16.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(
                    PhotoAngleType.NAMEPLATE,
                    PhotoAngleType.SERIAL_NUMBER,
                    PhotoAngleType.SEAL_STAMP,
                    PhotoAngleType.PASSPORT
                ).forEach { angle ->
                    FilterChip(selected = selectedAngle == angle, onClick = { selectedAngle = angle }, label = { Text(angle.shortTitle(), fontSize = 13.sp, fontWeight = FontWeight.Medium) }, colors = FilterChipDefaults.filterChipColors(containerColor = Color.White.copy(alpha = 0.14f), labelColor = Color.White, selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = Color.White), border = null)
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            AnimatedVisibility(visible = capturedFrames.isNotEmpty()) {
                LazyRow(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(capturedFrames, key = { it.id }) { frame ->
                        Box(modifier = Modifier.size(68.dp, 82.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(10.dp))) {
                            AsyncImage(model = frame.fileUri, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Text(frame.angleType.shortTitle(), color = Color.White, fontSize = 9.sp, maxLines = 1, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.65f)).padding(horizontal = 4.dp, vertical = 2.dp))
                            Box(modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp).background(Color.Black.copy(alpha = 0.7f), CircleShape).clickable { File(frame.filePath).delete(); capturedFrames.remove(frame) }, contentAlignment = Alignment.Center) { Icon(Icons.Default.Close, null, tint = Color.White, modifier = Modifier.size(13.dp)) }
                        }
                    }
                }
            }
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Surface(onClick = { if (!isCapturing) { isCapturing = true; val cur = selectedAngle; takeCompressedPhoto(context, imageCapture, cur, { f -> capturedFrames.add(f); isCapturing = false }, { isCapturing = false }) } }, modifier = Modifier.size(72.dp).align(Alignment.Center), shape = CircleShape, color = Color.White, border = BorderStroke(4.dp, Color.Gray)) { if (isCapturing) Box(contentAlignment = Alignment.Center) { CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp) } }
                if (capturedFrames.isNotEmpty()) { Button(onClick = { if (isTorchEnabled) cameraControl?.enableTorch(false); onFinishSeries(capturedFrames.toList()) }, modifier = Modifier.align(Alignment.CenterEnd), shape = RoundedCornerShape(12.dp)) { Text("Далее (${capturedFrames.size})", fontWeight = FontWeight.Bold); Spacer(modifier = Modifier.width(4.dp)); Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(18.dp)) } }
            }
        }
    }
}
private fun takeCompressedPhoto(context: Context, imageCapture: ImageCapture, angleType: PhotoAngleType, onSaved: (CapturedFrame) -> Unit, onError: (Exception) -> Unit) {
    val dir = File(context.filesDir, "inspection_photos").apply { mkdirs() }; val rawFile = File(dir, "raw_${System.currentTimeMillis()}.jpg"); val finalFile = File(dir, "si_${System.currentTimeMillis()}.jpg")
    imageCapture.takePicture(ImageCapture.OutputFileOptions.Builder(rawFile).build(), ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(output: ImageCapture.OutputFileResults) { CoroutineScope(Dispatchers.IO).launch { try { val rot = when (ExifInterface(rawFile.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }; val orig = BitmapFactory.decodeFile(rawFile.absolutePath)!!; val scale = (1600f / maxOf(orig.width, orig.height)).coerceAtMost(1f); val m = Matrix().apply { if (scale < 1f) postScale(scale, scale); if (rot != 0f) postRotate(rot) }; val proc = Bitmap.createBitmap(orig, 0, 0, orig.width, orig.height, m, true); FileOutputStream(finalFile).use { proc.compress(Bitmap.CompressFormat.JPEG, 85, it) }; if (proc != orig) proc.recycle(); orig.recycle(); rawFile.delete(); withContext(Dispatchers.Main) { onSaved(CapturedFrame(fileUri = Uri.fromFile(finalFile), filePath = finalFile.absolutePath, angleType = angleType)) } } catch (e: Exception) { withContext(Dispatchers.Main) { onError(e) } } } }
        override fun onError(e: ImageCaptureException) = onError(e)
    })
}
