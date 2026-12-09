package com.photobackup.app.worker

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.photobackup.app.PhotoBackupApp

/**
 * Runs backup for either a single rule (if KEY_RULE_ID > 0) or all enabled rules.
 */
class BackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as PhotoBackupApp
        val ruleId = inputData.getLong(KEY_RULE_ID, -1L)

        runCatching { setForeground(buildForegroundInfo("Preparing backup...")) }

        return try {
            if (ruleId > 0L) {
                val summary = app.repository.syncRule(ruleId) { progress ->
                    setProgress(workDataOf(KEY_PROGRESS to progress))
                    runCatching { setForeground(buildForegroundInfo(progress)) }
                }
                if (summary.failed > 0 && summary.uploaded == 0 && summary.blockedReason == null) {
                    Result.retry()
                } else {
                    Result.success(workDataOf(KEY_SUMMARY to summary.toDisplayString()))
                }
            } else {
                val summaries = app.repository.syncAllEnabledRules { progress ->
                    setProgress(workDataOf(KEY_PROGRESS to progress))
                    runCatching { setForeground(buildForegroundInfo(progress)) }
                }
                val totalUploaded = summaries.sumOf { it.uploaded }
                val totalDeleted = summaries.sumOf { it.deletedLocal }
                Result.success(
                    workDataOf(
                        KEY_SUMMARY to "Uploaded $totalUploaded file(s), cleaned up $totalDeleted"
                    )
                )
            }
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun buildForegroundInfo(contentText: String): ForegroundInfo {
        val notification: Notification =
            NotificationCompat.Builder(applicationContext, PhotoBackupApp.CHANNEL_BACKUP_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Photo Backup")
                .setContentText(contentText)
                .setOngoing(true)
                .setSilent(true)
                .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_RULE_ID = "rule_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_SUMMARY = "summary"
        private const val NOTIFICATION_ID = 4102
    }
}
