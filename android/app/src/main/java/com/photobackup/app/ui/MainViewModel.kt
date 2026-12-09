package com.photobackup.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.photobackup.app.PhotoBackupApp
import com.photobackup.app.data.local.BackupLogEntity
import com.photobackup.app.data.local.BackupRuleEntity
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.remote.DestinationDto
import com.photobackup.app.worker.BackupScheduler
import com.photobackup.app.worker.BackupWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UiBanner(
    val message: String,
    val isError: Boolean = false,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PhotoBackupApp
    private val repository = app.repository
    private val workManager = WorkManager.getInstance(application)

    val servers: StateFlow<List<ServerProfileEntity>> = repository.serversFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val rules: StateFlow<List<BackupRuleEntity>> = repository.rulesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val logs: StateFlow<List<BackupLogEntity>> = repository.logsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val isSyncRunning: StateFlow<Boolean> = workManager
        .getWorkInfosForUniqueWorkFlow(BackupScheduler.UNIQUE_IMMEDIATE_SYNC)
        .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val syncProgressText: StateFlow<String?> = workManager
        .getWorkInfosForUniqueWorkFlow(BackupScheduler.UNIQUE_IMMEDIATE_SYNC)
        .map { infos ->
            infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                ?.progress
                ?.getString(BackupWorker.KEY_PROGRESS)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _destinationsByServer = MutableStateFlow<Map<Long, List<DestinationDto>>>(emptyMap())
    val destinationsByServer: StateFlow<Map<Long, List<DestinationDto>>> = _destinationsByServer.asStateFlow()

    private val _banner = MutableStateFlow<UiBanner?>(null)
    val banner: StateFlow<UiBanner?> = _banner.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    fun dismissBanner() {
        _banner.value = null
    }

    fun persistFolderUri(uri: Uri) {
        repository.persistFolderPermission(uri)
    }

    // ── Servers ─────────────────────────────────────────────────────────────

    fun saveServer(server: ServerProfileEntity) {
        viewModelScope.launch {
            repository.saveServer(server)
            _banner.value = UiBanner("Saved server '${server.name}'")
        }
    }

    fun deleteServer(server: ServerProfileEntity) {
        viewModelScope.launch {
            repository.deleteServer(server)
            _banner.value = UiBanner("Deleted server '${server.name}'")
        }
    }

    fun testServer(server: ServerProfileEntity) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.testServerConnection(server)
                .onSuccess { (usedUrl, info) ->
                    val freeGb = info.allowedRoots.firstOrNull()?.freeBytes?.div(1_073_741_824.0) ?: 0.0
                    _banner.value = UiBanner(
                        "Connected to ${info.name} v${info.version} via $usedUrl " +
                            "(${info.stats.backedUpFiles} files, ${"%.1f".format(freeGb)} GB free)"
                    )
                    loadDestinations(server)
                }
                .onFailure { err ->
                    _banner.value = UiBanner("Connection failed: ${err.message}", isError = true)
                }
            _isBusy.value = false
        }
    }

    fun loadDestinations(server: ServerProfileEntity) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.fetchDestinations(server)
                .onSuccess { list ->
                    _destinationsByServer.value = _destinationsByServer.value + (server.id to list)
                }
                .onFailure { err ->
                    _banner.value = UiBanner(
                        "Could not load destinations from ${server.name}: ${err.message}",
                        isError = true,
                    )
                }
            _isBusy.value = false
        }
    }

    fun createRemoteDestination(
        server: ServerProfileEntity,
        id: String,
        name: String,
        path: String,
        organizeBy: String,
        onCreated: ((DestinationDto) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.createRemoteDestination(server, id, name, path, organizeBy)
                .onSuccess { created ->
                    _banner.value = UiBanner("Created destination '${created.name}' on ${server.name}")
                    loadDestinations(server)
                    onCreated?.invoke(created)
                }
                .onFailure { err ->
                    _banner.value = UiBanner("Failed to create destination: ${err.message}", isError = true)
                }
            _isBusy.value = false
        }
    }

    fun updateRemoteDestination(
        server: ServerProfileEntity,
        destinationId: String,
        name: String,
        path: String,
        organizeBy: String,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.updateRemoteDestination(server, destinationId, name, path, organizeBy, enabled)
                .onSuccess { updated ->
                    _banner.value = UiBanner("Updated destination '${updated.name}' (${updated.path})")
                    loadDestinations(server)
                }
                .onFailure { err ->
                    _banner.value = UiBanner("Failed to update destination: ${err.message}", isError = true)
                }
            _isBusy.value = false
        }
    }

    fun deleteRemoteDestination(server: ServerProfileEntity, destinationId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.deleteRemoteDestination(server, destinationId)
                .onSuccess {
                    _banner.value = UiBanner("Unregistered destination '$destinationId' (server files kept)")
                    loadDestinations(server)
                }
                .onFailure { err ->
                    _banner.value = UiBanner("Failed to delete destination: ${err.message}", isError = true)
                }
            _isBusy.value = false
        }
    }

    fun reindexRemoteDestination(server: ServerProfileEntity, destinationId: String) {
        viewModelScope.launch {
            _isBusy.value = true
            repository.reindexRemoteDestination(server, destinationId)
                .onSuccess { res ->
                    _banner.value = UiBanner(
                        "Reindexed '$destinationId': ${res.scanned} scanned, ${res.newlyIndexed} new, ${res.alreadyIndexed} existing"
                    )
                    loadDestinations(server)
                }
                .onFailure { err ->
                    _banner.value = UiBanner("Reindex failed: ${err.message}", isError = true)
                }
            _isBusy.value = false
        }
    }

    // ── Backup Rules ────────────────────────────────────────────────────────

    fun saveRule(rule: BackupRuleEntity) {
        viewModelScope.launch {
            repository.saveRule(rule)
            BackupScheduler.ensureBackgroundWatchersScheduled(app)
            _banner.value = UiBanner("Saved rule '${rule.name}'")
        }
    }

    fun toggleRuleEnabled(rule: BackupRuleEntity, enabled: Boolean) {
        viewModelScope.launch {
            repository.saveRule(rule.copy(enabled = enabled))
        }
    }

    fun deleteRule(rule: BackupRuleEntity) {
        viewModelScope.launch {
            repository.deleteRule(rule)
            _banner.value = UiBanner("Removed rule '${rule.name}'")
        }
    }

    fun syncAllNow() {
        BackupScheduler.enqueueSyncNow(app)
        _banner.value = UiBanner("Started backup for all enabled rules")
    }

    fun syncRuleNow(rule: BackupRuleEntity) {
        BackupScheduler.enqueueSyncNow(app, rule.id)
        _banner.value = UiBanner("Started backup for '${rule.name}'")
    }

    fun clearLogs() {
        viewModelScope.launch {
            repository.clearLogs()
        }
    }
}
