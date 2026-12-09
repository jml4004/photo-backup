package com.photobackup.app.worker

import android.content.Context
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Manages WorkManager jobs for:
 *  1. Automatic near-instant backup via ContentUriTrigger (new photos/videos/files)
 *  2. Periodic background scan (every 15 min) for SAF document folders & offline retries
 *  3. On-demand manual sync (global or single rule)
 */
object BackupScheduler {
    const val UNIQUE_IMMEDIATE_SYNC = "photo_backup_immediate_sync"
    const val UNIQUE_PERIODIC_SYNC = "photo_backup_periodic_sync"
    const val UNIQUE_MEDIA_WATCHER = "photo_backup_media_content_watcher"

    fun ensureBackgroundWatchersScheduled(context: Context) {
        scheduleMediaContentWatcher(context)
        schedulePeriodicSync(context)
    }

    fun scheduleMediaContentWatcher(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Files.getContentUri("external"), true)
            .setTriggerContentUpdateDelay(10, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(60, TimeUnit.SECONDS)
            .build()

        val request = OneTimeWorkRequestBuilder<MediaTriggerWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_MEDIA_WATCHER,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun schedulePeriodicSync(context: Context, intervalMinutes: Long = 15L) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<BackupWorker>(
            intervalMinutes.coerceAtLeast(15L),
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_SYNC,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun enqueueSyncNow(context: Context, ruleId: Long = -1L) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(BackupWorker.KEY_RULE_ID to ruleId))
            .build()

        val uniqueName = if (ruleId > 0L) "${UNIQUE_IMMEDIATE_SYNC}_$ruleId" else UNIQUE_IMMEDIATE_SYNC
        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
