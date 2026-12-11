package ru.metrolog.scanner.data.local
import android.content.Context
import androidx.room.*
import ru.metrolog.scanner.data.local.dao.InspectionDao
import ru.metrolog.scanner.data.local.entity.*
class EnumConverters {
    @TypeConverter fun fromSyncStatus(v: ArshinSyncStatus): String = v.name
    @TypeConverter fun toSyncStatus(v: String): ArshinSyncStatus =
        runCatching { ArshinSyncStatus.valueOf(v) }.getOrDefault(ArshinSyncStatus.DRAFT)
    @TypeConverter fun fromVerdict(v: VerificationVerdict): String = v.name
    @TypeConverter fun toVerdict(v: String): VerificationVerdict =
        runCatching { VerificationVerdict.valueOf(v) }.getOrDefault(VerificationVerdict.UNKNOWN)
    @TypeConverter fun fromAngleType(v: PhotoAngleType): String = v.name
    @TypeConverter fun toAngleType(v: String): PhotoAngleType = PhotoAngleType.valueOf(v)
}
@Database(entities = [InspectionItemEntity::class, InspectionPhotoEntity::class, ArshinResultEntity::class], version = 1, exportSchema = false)
@TypeConverters(EnumConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun inspectionDao(): InspectionDao
    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null
        fun getInstance(context: Context): AppDatabase = INSTANCE ?: synchronized(this) { INSTANCE ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "metrolog_scanner.db").build().also { INSTANCE = it } }
    }
}
