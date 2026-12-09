package com.photobackup.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.photobackup.app.data.local.AppDatabase
import com.photobackup.app.data.remote.BackupApiClient
import com.photobackup.app.data.repository.BackupRepository
import com.photobackup.app.worker.BackupScheduler

class PhotoBackupApp : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var apiClient: BackupApiClient
        private set

    lateinit var repository: BackupRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        apiClient = BackupApiClient()
        repository = BackupRepository(this, database, apiClient)

        createNotificationChannels()
        BackupScheduler.ensureBackgroundWatchersScheduled(this)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_BACKUP_PROGRESS,
                "Backup Progress",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows progress while automatic photo and file backups are running."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_BACKUP_PROGRESS = "photo_backup_progress"
    }
}
