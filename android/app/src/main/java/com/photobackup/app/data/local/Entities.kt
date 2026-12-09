package com.photobackup.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Controls which networks and server URLs a backup rule is allowed to use.
 */
enum class NetworkMode(val label: String, val description: String) {
    WIFI_ONLY_LOCAL(
        label = "Wi-Fi Only (Local LAN)",
        description = "Only backs up on Wi-Fi using the local server URL."
    ),
    WIFI_ANY(
        label = "Any Wi-Fi (Local + Remote)",
        description = "Only on Wi-Fi. Tries Local URL first, then Remote Internet URL."
    ),
    WIFI_AND_CELLULAR_REMOTE(
        label = "Wi-Fi + Cellular (Remote Internet)",
        description = "Backs up anywhere using Local URL on home Wi-Fi or Remote URL over internet/cellular."
    ),
}

enum class BackupLogStatus {
    UPLOADED,
    DUPLICATE,
    DELETED_LOCAL,
    SKIPPED_NETWORK,
    FAILED,
}

@Entity(tableName = "server_profiles")
data class ServerProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val localUrl: String,
    val remoteUrl: String = "",
    val apiToken: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "backup_rules",
    foreignKeys = [
        ForeignKey(
            entity = ServerProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("serverId")],
)
data class BackupRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val serverId: Long,
    val destinationId: String,
    val destinationName: String,
    val sourceTreeUri: String,
    val sourceFolderDisplay: String,
    val includeSubfolders: Boolean = true,
    val networkMode: NetworkMode = NetworkMode.WIFI_ONLY_LOCAL,
    val requireCharging: Boolean = false,
    val deleteAfterBackup: Boolean = false,
    val enabled: Boolean = true,
    val lastSyncAtMs: Long? = null,
    val lastSyncSummary: String = "Never synced",
)

@Entity(
    tableName = "synced_files",
    foreignKeys = [
        ForeignKey(
            entity = BackupRuleEntity::class,
            parentColumns = ["id"],
            childColumns = ["ruleId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["ruleId", "documentUri"], unique = true),
        Index(value = ["ruleId", "sha256"]),
    ],
)
data class SyncedFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ruleId: Long,
    val documentUri: String,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val sha256: String,
    val remoteStoredPath: String,
    val deletedLocally: Boolean = false,
    val syncedAtMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "backup_logs",
    indices = [Index("timestampMs")],
)
data class BackupLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ruleId: Long?,
    val ruleName: String,
    val filename: String,
    val status: BackupLogStatus,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis(),
)
