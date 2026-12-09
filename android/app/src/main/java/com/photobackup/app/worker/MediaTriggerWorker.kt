package com.photobackup.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.photobackup.app.PhotoBackupApp

/**
 * Triggered automatically by Android WorkManager's ContentUriTrigger whenever a new
 * picture, video, or external file is created, then immediately re-arms itself.
 */
class MediaTriggerWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as PhotoBackupApp
        return try {
            app.repository.syncAllEnabledRules()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        } finally {
            // Re-arm watcher so the next newly created photo/document triggers again
            BackupScheduler.scheduleMediaContentWatcher(applicationContext)
        }
    }
}
