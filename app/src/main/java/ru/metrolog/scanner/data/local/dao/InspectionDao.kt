package ru.metrolog.scanner.data.local.dao
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import ru.metrolog.scanner.data.local.entity.*
@Dao
interface InspectionDao {
    @Transaction @Query("SELECT * FROM inspection_items ORDER BY updatedAt DESC") fun observeAllInspections(): Flow<List<InspectionFullDetails>>
    @Transaction @Query("SELECT * FROM inspection_items WHERE id = :id LIMIT 1") suspend fun getInspectionDetailsById(id: Long): InspectionFullDetails?
    @Query("SELECT * FROM inspection_items WHERE id = :id LIMIT 1") suspend fun getItemById(id: Long): InspectionItemEntity?
    @Query("SELECT * FROM inspection_items WHERE syncStatus = :status") suspend fun getAllPendingSyncItems(status: ArshinSyncStatus = ArshinSyncStatus.PENDING_SYNC): List<InspectionItemEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertInspectionItem(item: InspectionItemEntity): Long
    @Query("UPDATE inspection_items SET syncStatus = :status, verdict = :verdict, updatedAt = :updatedAt WHERE id = :itemId") suspend fun updateSyncStatus(itemId: Long, status: ArshinSyncStatus, verdict: VerificationVerdict, updatedAt: Long = System.currentTimeMillis())
    @Query("DELETE FROM inspection_photos WHERE inspectionId = :inspectionId") suspend fun deletePhotosByInspectionId(inspectionId: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertPhotos(photos: List<InspectionPhotoEntity>)
    @Transaction suspend fun replacePhotosForInspection(inspectionId: Long, photos: List<InspectionPhotoEntity>) { deletePhotosByInspectionId(inspectionId); if (photos.isNotEmpty()) insertPhotos(photos) }
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertArshinResult(result: ArshinResultEntity)
    @Transaction suspend fun saveArshinResultAndUpdateItem(itemId: Long, result: ArshinResultEntity, syncStatus: ArshinSyncStatus, verdict: VerificationVerdict) { insertArshinResult(result); updateSyncStatus(itemId, syncStatus, verdict) }
    @Query("DELETE FROM inspection_items WHERE id = :itemId") suspend fun deleteInspectionById(itemId: Long)
}
