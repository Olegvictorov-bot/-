package ru.metrolog.scanner.util
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import ru.metrolog.scanner.data.local.entity.PhotoAngleType
import ru.metrolog.scanner.ui.camera.CapturedFrame
import java.io.*
object GalleryPhotoImporter {
    suspend fun importUrisToFrames(context: Context, uris: List<Uri>): List<CapturedFrame> = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "inspection_photos").apply { mkdirs() }
        uris.mapIndexedNotNull { idx, uri -> runCatching { val dest = File(dir, "gal_${System.currentTimeMillis()}_$idx.jpg"); context.contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(dest).use { inp.copyTo(it) } }; CapturedFrame(System.nanoTime() + idx, Uri.fromFile(dest), dest.absolutePath, PhotoAngleType.OVERVIEW) }.getOrNull() }
    }
}
