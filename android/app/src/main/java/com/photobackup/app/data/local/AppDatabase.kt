package com.photobackup.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter
    fun fromNetworkMode(mode: NetworkMode): String = mode.name

    @TypeConverter
    fun toNetworkMode(raw: String): NetworkMode =
        runCatching { NetworkMode.valueOf(raw) }.getOrDefault(NetworkMode.WIFI_ONLY_LOCAL)

    @TypeConverter
    fun fromLogStatus(status: BackupLogStatus): String = status.name

    @TypeConverter
    fun toLogStatus(raw: String): BackupLogStatus =
        runCatching { BackupLogStatus.valueOf(raw) }.getOrDefault(BackupLogStatus.FAILED)
}

@Database(
    entities = [
        ServerProfileEntity::class,
        BackupRuleEntity::class,
        SyncedFileEntity::class,
        BackupLogEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverProfileDao(): ServerProfileDao
    abstract fun backupRuleDao(): BackupRuleDao
    abstract fun syncedFileDao(): SyncedFileDao
    abstract fun backupLogDao(): BackupLogDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "photo_backup.db",
                ).build().also { instance = it }
            }
    }
}
