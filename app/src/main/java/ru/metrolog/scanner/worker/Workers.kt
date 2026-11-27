package ru.metrolog.scanner.worker
import android.content.Context
import androidx.work.*
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.repository.*
import java.io.File
class ArshinSyncWorker(ctx: Context, params: WorkerParameters, private val dao: InspectionDao, private val repo: ArshinRepository) : CoroutineWorker(ctx, params) {
    companion object { const val KEY_INSPECTION_ID = "inspection_id" }
    override suspend fun doWork(): Result { val id = inputData.getLong(KEY_INSPECTION_ID, -1L); val items = if (id > 0) listOfNotNull(dao.getItemById(id)) else dao.getAllPendingSyncItems(); if (items.isEmpty()) return Result.success(); var fail = false; for (it in items) if (repo.verifyAndSaveInstrument(it) is ArshinCheckOutcome.Error) fail = true; return if (fail) Result.retry() else Result.success() }
}
class StorageCleanupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result { val dir = File(applicationContext.filesDir, "inspection_photos"); if (!dir.exists()) return Result.success(); val cutoff = System.currentTimeMillis() - (45L * 24 * 60 * 60 * 1000); dir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }; return Result.success() }
}
class MetrologWorkerFactory(private val dao: InspectionDao, private val repo: ArshinRepository) : WorkerFactory() {
    override fun createWorker(ctx: Context, name: String, params: WorkerParameters): ListenableWorker? = when (name) { ArshinSyncWorker::class.java.name -> ArshinSyncWorker(ctx, params, dao, repo); StorageCleanupWorker::class.java.name -> StorageCleanupWorker(ctx, params); else -> null }
}
