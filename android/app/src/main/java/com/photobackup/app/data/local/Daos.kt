package com.photobackup.app.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ServerProfileDao {
    @Query("SELECT * FROM server_profiles ORDER BY name ASC")
    fun observeAll(): Flow<List<ServerProfileEntity>>

    @Query("SELECT * FROM server_profiles ORDER BY name ASC")
    suspend fun getAll(): List<ServerProfileEntity>

    @Query("SELECT * FROM server_profiles WHERE id = :id")
    suspend fun getById(id: Long): ServerProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(server: ServerProfileEntity): Long

    @Update
    suspend fun update(server: ServerProfileEntity)

    @Delete
    suspend fun delete(server: ServerProfileEntity)
}

@Dao
interface BackupRuleDao {
    @Query("SELECT * FROM backup_rules ORDER BY name ASC")
    fun observeAll(): Flow<List<BackupRuleEntity>>

    @Query("SELECT * FROM backup_rules WHERE enabled = 1 ORDER BY id ASC")
    suspend fun getEnabledRules(): List<BackupRuleEntity>

    @Query("SELECT * FROM backup_rules WHERE id = :id")
    suspend fun getById(id: Long): BackupRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rule: BackupRuleEntity): Long

    @Update
    suspend fun update(rule: BackupRuleEntity)

    @Delete
    suspend fun delete(rule: BackupRuleEntity)

    @Query("UPDATE backup_rules SET lastSyncAtMs = :syncedAtMs, lastSyncSummary = :summary WHERE id = :ruleId")
    suspend fun updateSyncStatus(ruleId: Long, syncedAtMs: Long, summary: String)
}

@Dao
interface SyncedFileDao {
    @Query("SELECT * FROM synced_files WHERE ruleId = :ruleId AND documentUri = :documentUri LIMIT 1")
    suspend fun findByUri(ruleId: Long, documentUri: String): SyncedFileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(file: SyncedFileEntity)

    @Query("SELECT COUNT(*) FROM synced_files WHERE ruleId = :ruleId")
    suspend fun countForRule(ruleId: Long): Int
}

@Dao
interface BackupLogDao {
    @Query("SELECT * FROM backup_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<BackupLogEntity>>

    @Insert
    suspend fun insert(log: BackupLogEntity)

    @Query("DELETE FROM backup_logs")
    suspend fun clearAll()

    @Query(
        """
        DELETE FROM backup_logs
        WHERE id NOT IN (
            SELECT id FROM backup_logs ORDER BY timestampMs DESC LIMIT :keepCount
        )
        """
    )
    suspend fun trimOld(keepCount: Int = 500)
}
