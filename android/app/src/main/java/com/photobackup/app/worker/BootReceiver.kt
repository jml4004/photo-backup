package com.photobackup.app.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Re-arms the automatic ContentUriTrigger and periodic backup workers after phone reboot.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            BackupScheduler.ensureBackgroundWatchersScheduled(context)
        }
    }
}
