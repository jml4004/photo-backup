package com.photobackup.app.data.repository

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.photobackup.app.data.local.AppDatabase
import com.photobackup.app.data.local.BackupLogEntity
import com.photobackup.app.data.local.BackupLogStatus
import com.photobackup.app.data.local.BackupRuleEntity
import com.photobackup.app.data.local.NetworkMode
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.local.SyncedFileEntity
import com.photobackup.app.data.remote.BackupApiClient
import com.photobackup.app.data.remote.CheckFileItemDto
import com.photobackup.app.data.remote.CreateDestinationRequest
import com.photobackup.app.data.remote.DestinationDto
import com.photobackup.app.data.remote.DestinationPhotosResponse
import com.photobackup.app.data.remote.EndpointResolution
import com.photobackup.app.data.remote.EndpointResolver
import com.photobackup.app.data.remote.InitUploadRequest
import com.photobackup.app.data.remote.NetworkSnapshot
import com.photobackup.app.data.remote.ReindexResponse
import com.photobackup.app.data.remote.RemoteFileInfoDto
import com.photobackup.app.data.remote.RemotePhotoDto
import com.photobackup.app.data.remote.ServerInfoResponse
import com.photobackup.app.data.remote.UpdateDestinationRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class RuleSyncSummary(
    val ruleId: Long,
    val ruleName: String,
    val uploaded: Int = 0,
    val duplicates: Int = 0,
    val deletedLocal: Int = 0,
    val skippedAlreadySynced: Int = 0,
    val failed: Int = 0,
    val blockedReason: String? = null,
) {
    fun toDisplayString(): String {
        if (blockedReason != null) return blockedReason
        val parts = mutableListOf<String>()
        if (uploaded > 0) parts += "$uploaded uploaded"
        if (duplicates > 0) parts += "$duplicates already on server"
        if (deletedLocal > 0) parts += "$deletedLocal cleaned up"
        if (failed > 0) parts += "$failed failed"
        return if (parts.isEmpty()) "Up to date" else parts.joinToString(" • ")
    }
}

/**
 * Pure, unit-testable helper functions for file filtering, relative path building,
 * and strict post-backup deletion safety.
 */
object BackupSafetyRules {
    fun shouldSkipFilename(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith(".")) return true
        if (trimmed.endsWith(".tmp", ignoreCase = true) || trimmed.endsWith(".part", ignoreCase = true)) {
            return true
        }
        return false
    }

    fun buildRelativePath(prefix: String, filename: String): String {
        val cleanPrefix = prefix.trim().trim('/')
        val cleanName = filename.trim().trim('/')
        return if (cleanPrefix.isEmpty()) cleanName else "$cleanPrefix/$cleanName"
    }

    fun canSafelyDeleteLocalFile(
        deleteAfterBackupEnabled: Boolean,
        serverVerified: Boolean,
        serverSafeToDelete: Boolean,
        localSha256: String,
        serverSha256: String,
    ): Boolean {
        if (!deleteAfterBackupEnabled) return false
        if (!serverVerified || !serverSafeToDelete) return false
        if (localSha256.length != 64) return false
        return localSha256.equals(serverSha256, ignoreCase = true)
    }

    /**
     * Converts an ExternalStorageProvider SAF document ID (e.g. "primary:DCIM/Camera/IMG.jpg")
     * into an absolute filesystem path for fallback deletion when MANAGE_EXTERNAL_STORAGE is granted.
     */
    fun resolveExternalStoragePath(documentId: String, primaryRootPath: String): String? {
        val colonIdx = documentId.indexOf(':')
        if (colonIdx <= 0) return null
        val volume = documentId.substring(0, colonIdx).trim()
        val relPath = documentId.substring(colonIdx + 1).trim().trimStart('/')
        if (relPath.contains('\u0000')) return null
        if (relPath.split('/').any { it == ".." }) return null

        val cleanRoot = primaryRootPath.trimEnd('/')
        return when {
            volume.equals("primary", ignoreCase = true) -> {
                if (relPath.isEmpty()) cleanRoot else "$cleanRoot/$relPath"
            }
            volume.equals("home", ignoreCase = true) -> {
                if (relPath.isEmpty()) "$cleanRoot/Documents" else "$cleanRoot/Documents/$relPath"
            }
            volume.all { it.isLetterOrDigit() || it == '-' || it == '_' } -> {
                if (relPath.isEmpty()) "/storage/$volume" else "/storage/$volume/$relPath"
            }
            else -> null
        }
    }
}

private data class LocalDocumentItem(
    val uri: Uri,
    val filename: String,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

class BackupRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val api: BackupApiClient,
) {
    private val resolver = EndpointResolver { url -> api.probeHealth(url) }

    val serversFlow: Flow<List<ServerProfileEntity>> = db.serverProfileDao().observeAll()
    val rulesFlow: Flow<List<BackupRuleEntity>> = db.backupRuleDao().observeAll()
    val logsFlow: Flow<List<BackupLogEntity>> = db.backupLogDao().observeRecent(200)

    // ── Servers & Destinations ──────────────────────────────────────────────

    suspend fun saveServer(server: ServerProfileEntity): Long =
        if (server.id == 0L) db.serverProfileDao().insert(server)
        else {
            db.serverProfileDao().update(server)
            server.id
        }

    suspend fun deleteServer(server: ServerProfileEntity) = db.serverProfileDao().delete(server)

    suspend fun saveRule(rule: BackupRuleEntity): Long =
        if (rule.id == 0L) db.backupRuleDao().insert(rule)
        else {
            db.backupRuleDao().update(rule)
            rule.id
        }

    suspend fun deleteRule(rule: BackupRuleEntity) = db.backupRuleDao().delete(rule)

    suspend fun clearLogs() = db.backupLogDao().clearAll()

    fun persistFolderPermission(treeUri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }.onFailure {
            // Fall back to read-only permission if provider denies write
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    fun getCurrentNetworkSnapshot(): NetworkSnapshot {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = cm.activeNetwork ?: return NetworkSnapshot(false, isWifi = false, isCellular = false)
        val caps = cm.getNetworkCapabilities(active)
            ?: return NetworkSnapshot(false, isWifi = false, isCellular = false)
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        return NetworkSnapshot(isConnected = connected, isWifi = wifi, isCellular = cellular)
    }

    private fun isDeviceCharging(): Boolean {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.isCharging
    }

    suspend fun resolveReachableUrl(
        server: ServerProfileEntity,
        mode: NetworkMode = NetworkMode.WIFI_AND_CELLULAR_REMOTE,
    ): EndpointResolution = resolver.resolve(server, mode, getCurrentNetworkSnapshot())

    suspend fun testServerConnection(server: ServerProfileEntity): Result<Pair<String, ServerInfoResponse>> =
        runCatching {
            val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
            when (res) {
                is EndpointResolution.Blocked -> throw IOException(res.reason)
                is EndpointResolution.Ready -> {
                    val info = api.getServerInfo(res.baseUrl, server.apiToken)
                    res.baseUrl to info
                }
            }
        }

    suspend fun fetchDestinations(server: ServerProfileEntity): Result<List<DestinationDto>> =
        runCatching {
            val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
            when (res) {
                is EndpointResolution.Blocked -> throw IOException(res.reason)
                is EndpointResolution.Ready -> api.listDestinations(res.baseUrl, server.apiToken)
            }
        }

    suspend fun createRemoteDestination(
        server: ServerProfileEntity,
        id: String,
        name: String,
        path: String,
        organizeBy: String,
    ): Result<DestinationDto> = runCatching {
        val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
        when (res) {
            is EndpointResolution.Blocked -> throw IOException(res.reason)
            is EndpointResolution.Ready -> api.createDestination(
                baseUrl = res.baseUrl,
                token = server.apiToken,
                request = CreateDestinationRequest(
                    id = id.trim().lowercase(),
                    name = name.trim(),
                    path = path.trim(),
                    organizeBy = organizeBy,
                ),
            )
        }
    }

    suspend fun updateRemoteDestination(
        server: ServerProfileEntity,
        destinationId: String,
        name: String,
        path: String,
        organizeBy: String,
        enabled: Boolean,
    ): Result<DestinationDto> = runCatching {
        val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
        when (res) {
            is EndpointResolution.Blocked -> throw IOException(res.reason)
            is EndpointResolution.Ready -> api.updateDestination(
                baseUrl = res.baseUrl,
                token = server.apiToken,
                destinationId = destinationId,
                request = UpdateDestinationRequest(
                    name = name.trim(),
                    path = path.trim(),
                    organizeBy = organizeBy,
                    enabled = enabled,
                ),
            )
        }
    }

    suspend fun deleteRemoteDestination(
        server: ServerProfileEntity,
        destinationId: String,
    ): Result<Unit> = runCatching {
        val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
        when (res) {
            is EndpointResolution.Blocked -> throw IOException(res.reason)
            is EndpointResolution.Ready ->
                api.deleteDestination(res.baseUrl, server.apiToken, destinationId)
        }
    }

    suspend fun reindexRemoteDestination(
        server: ServerProfileEntity,
        destinationId: String,
    ): Result<ReindexResponse> = runCatching {
        val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
        when (res) {
            is EndpointResolution.Blocked -> throw IOException(res.reason)
            is EndpointResolution.Ready ->
                api.reindexDestination(res.baseUrl, server.apiToken, destinationId)
        }
    }

    suspend fun fetchGalleryPhotos(
        server: ServerProfileEntity,
        destinationId: String,
        limit: Int = 60,
        offset: Int = 0,
        mediaFilter: String = "all",
        favoritesOnly: Boolean = false,
        year: Int? = null,
        query: String? = null,
    ): Result<Pair<String, DestinationPhotosResponse>> = runCatching {
        val res = resolveReachableUrl(server, NetworkMode.WIFI_AND_CELLULAR_REMOTE)
        when (res) {
            is EndpointResolution.Blocked -> throw IOException(res.reason)
            is EndpointResolution.Ready -> {
                val page = api.listDestinationPhotos(
                    baseUrl = res.baseUrl,
                    token = server.apiToken,
                    destinationId = destinationId,
                    order = "newest",
                    limit = limit,
                    offset = offset,
                    includeVideos = true,
                    mediaFilter = mediaFilter,
                    favoritesOnly = favoritesOnly,
                    year = year,
                    query = query,
                )
                res.baseUrl to page
            }
        }
    }

    suspend fun toggleRemoteFavorite(
        baseUrl: String,
        token: String,
        fileId: Long,
        isFavorite: Boolean,
    ): Result<Boolean> = runCatching {
        api.setFileFavorite(baseUrl, token, fileId, isFavorite).isFavorite
    }

    suspend fun fetchRemoteFileInfo(
        baseUrl: String,
        token: String,
        fileId: Long,
    ): Result<RemoteFileInfoDto> = runCatching {
        api.getFileInfo(baseUrl, token, fileId)
    }

    suspend fun deleteRemoteFiles(
        baseUrl: String,
        token: String,
        fileIds: List<Long>,
    ): Result<List<Long>> = runCatching {
        if (fileIds.size == 1) {
            api.deleteRemoteFile(baseUrl, token, fileIds.first())
            fileIds
        } else {
            api.batchDeleteRemoteFiles(baseUrl, token, fileIds).deletedIds
        }
    }

    suspend fun prepareFilesForShare(
        baseUrl: String,
        token: String,
        photos: List<RemotePhotoDto>,
    ): Result<List<Pair<Uri, String>>> = withContext(Dispatchers.IO) {
        runCatching {
            val shareDir = File(context.cacheDir, "shared").apply { mkdirs() }
            // Keep cache tidy by purging files older than 1 hour
            val cutoff = System.currentTimeMillis() - 3_600_000L
            shareDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }

            val authority = "${context.packageName}.fileprovider"
            photos.map { item ->
                val bytes = api.downloadFileBytes(baseUrl, token, item.contentUrl)
                val safeName = item.filename.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val outFile = File(shareDir, "${item.id}_$safeName")
                outFile.writeBytes(bytes)
                val uri = FileProvider.getUriForFile(context, authority, outFile)
                val ext = item.filename.substringAfterLast('.', "").lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: if (item.mediaType == "video") "video/*" else "image/*"
                uri to mime
            }
        }
    }

    suspend fun saveRemotePhotoToPhone(
        baseUrl: String,
        token: String,
        photo: RemotePhotoDto,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = api.downloadFileBytes(baseUrl, token, photo.contentUrl)
            val isVideo = photo.mediaType == "video"
            val defaultExt = if (isVideo) "mp4" else "jpg"
            val ext = photo.filename.substringAfterLast('.', defaultExt).lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: if (isVideo) "video/mp4" else "image/jpeg"

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, photo.filename)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val dir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/PhotoBackup")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }
            val collection = if (isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val resolver = context.contentResolver
            val insertedUri = resolver.insert(collection, values)
                ?: throw IOException("Could not create MediaStore entry for ${photo.filename}")

            resolver.openOutputStream(insertedUri)?.use { out ->
                out.write(bytes)
            } ?: throw IOException("Could not open MediaStore output stream")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(insertedUri, doneValues, null, null)
            }
            val destFolder = if (isVideo) "Movies/PhotoBackup" else "Pictures/PhotoBackup"
            "Saved '${photo.filename}' to $destFolder"
        }
    }

    // ── Core 1-Way Backup Sync Engine ───────────────────────────────────────

    suspend fun syncAllEnabledRules(
        onProgress: (suspend (message: String) -> Unit)? = null,
    ): List<RuleSyncSummary> {
        val rules = db.backupRuleDao().getEnabledRules()
        val summaries = mutableListOf<RuleSyncSummary>()
        for (rule in rules) {
            summaries += syncRule(rule.id, onProgress)
        }
        db.backupLogDao().trimOld(500)
        return summaries
    }

    suspend fun syncRule(
        ruleId: Long,
        onProgress: (suspend (message: String) -> Unit)? = null,
    ): RuleSyncSummary = withContext(Dispatchers.IO) {
        val rule = db.backupRuleDao().getById(ruleId)
            ?: return@withContext RuleSyncSummary(ruleId, "Unknown", blockedReason = "Rule not found.")

        val server = db.serverProfileDao().getById(rule.serverId)
            ?: return@withContext RuleSyncSummary(rule.id, rule.name, blockedReason = "Server not found.")

        if (rule.requireCharging && !isDeviceCharging()) {
            val summary = RuleSyncSummary(rule.id, rule.name, blockedReason = "Waiting for charger")
            db.backupRuleDao().updateSyncStatus(rule.id, System.currentTimeMillis(), summary.toDisplayString())
            return@withContext summary
        }

        val network = getCurrentNetworkSnapshot()
        val resolution = resolver.resolve(server, rule.networkMode, network)
        val baseUrl = when (resolution) {
            is EndpointResolution.Blocked -> {
                val summary = RuleSyncSummary(rule.id, rule.name, blockedReason = resolution.reason)
                db.backupRuleDao().updateSyncStatus(rule.id, System.currentTimeMillis(), summary.toDisplayString())
                return@withContext summary
            }
            is EndpointResolution.Ready -> resolution.baseUrl
        }

        val serverInfo = runCatching { api.getServerInfo(baseUrl, server.apiToken) }.getOrElse { err ->
            val msg = "Server auth/info error: ${err.message}"
            logEvent(rule, "*", BackupLogStatus.FAILED, msg)
            db.backupRuleDao().updateSyncStatus(rule.id, System.currentTimeMillis(), msg)
            return@withContext RuleSyncSummary(rule.id, rule.name, failed = 1, blockedReason = msg)
        }

        val treeUri = Uri.parse(rule.sourceTreeUri)
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
        if (rootDoc == null || !rootDoc.canRead()) {
            val msg = "Folder permission lost. Re-select folder in rule settings."
            logEvent(rule, rule.sourceFolderDisplay, BackupLogStatus.FAILED, msg)
            db.backupRuleDao().updateSyncStatus(rule.id, System.currentTimeMillis(), msg)
            return@withContext RuleSyncSummary(rule.id, rule.name, failed = 1, blockedReason = msg)
        }

        onProgress?.invoke("Scanning ${rule.name}...")
        val items = collectDocuments(rootDoc, prefix = "", recursive = rule.includeSubfolders)

        var uploaded = 0
        var duplicates = 0
        var deletedLocal = 0
        var skippedAlreadySynced = 0
        var failed = 0
        val deviceId = "${Build.MANUFACTURER}-${Build.MODEL}".replace(" ", "_")

        for ((index, item) in items.withIndex()) {
            val cached = db.syncedFileDao().findByUri(rule.id, item.uri.toString())
            val unchangedCache = cached != null &&
                cached.sizeBytes == item.sizeBytes &&
                cached.lastModifiedMs == item.lastModifiedMs

            if (unchangedCache && !rule.deleteAfterBackup) {
                skippedAlreadySynced++
                continue
            }

            onProgress?.invoke("${rule.name}: ${index + 1}/${items.size} (${item.filename})")

            try {
                val localSha = computeSha256(context.contentResolver, item.uri)
                val checkResp = api.checkFiles(
                    baseUrl = baseUrl,
                    token = server.apiToken,
                    items = listOf(
                        CheckFileItemDto(
                            destinationId = rule.destinationId,
                            sha256 = localSha,
                            filename = item.filename,
                            relativePath = item.relativePath,
                            sizeBytes = item.sizeBytes,
                        )
                    ),
                ).firstOrNull()

                val verifiedOnServer: Boolean
                val safeToDelete: Boolean
                val serverSha: String
                val remotePath: String

                if (checkResp != null && checkResp.status == "already_backed_up" && checkResp.safeToDelete) {
                    verifiedOnServer = true
                    safeToDelete = true
                    serverSha = checkResp.sha256
                    remotePath = checkResp.storedPath.orEmpty()
                    duplicates++
                    logEvent(rule, item.relativePath, BackupLogStatus.DUPLICATE, "Already backed up on server")
                } else {
                    val result = uploadItem(
                        baseUrl = baseUrl,
                        token = server.apiToken,
                        rule = rule,
                        item = item,
                        localSha = localSha,
                        deviceId = deviceId,
                        maxSingleUploadBytes = serverInfo.limits.maxSingleUploadBytes,
                        chunkSizeBytes = serverInfo.limits.chunkSizeBytes,
                    )
                    verifiedOnServer = result.verified
                    safeToDelete = result.safeToDelete
                    serverSha = result.sha256
                    remotePath = result.storedPath
                    if (result.status == "duplicate") {
                        duplicates++
                        logEvent(rule, item.relativePath, BackupLogStatus.DUPLICATE, "Deduplicated on server")
                    } else {
                        uploaded++
                        logEvent(rule, item.relativePath, BackupLogStatus.UPLOADED, "Verified & saved to ${rule.destinationId}")
                    }
                }

                var wasDeleted = false
                if (BackupSafetyRules.canSafelyDeleteLocalFile(
                        deleteAfterBackupEnabled = rule.deleteAfterBackup,
                        serverVerified = verifiedOnServer,
                        serverSafeToDelete = safeToDelete,
                        localSha256 = localSha,
                        serverSha256 = serverSha,
                    )
                ) {
                    wasDeleted = deleteDocumentSafely(item.uri)
                    if (wasDeleted) {
                        deletedLocal++
                        logEvent(rule, item.relativePath, BackupLogStatus.DELETED_LOCAL, "Removed local copy after SHA-256 verification")
                    } else {
                        val hint = if (!hasAllFilesAccess()) {
                            "Backed up safely, but Android denied local deletion (grant All Files Access in Rules tab)"
                        } else {
                            "Backed up safely, but Android denied local deletion"
                        }
                        logEvent(rule, item.relativePath, BackupLogStatus.FAILED, hint)
                    }
                }

                db.syncedFileDao().upsert(
                    SyncedFileEntity(
                        id = cached?.id ?: 0L,
                        ruleId = rule.id,
                        documentUri = item.uri.toString(),
                        relativePath = item.relativePath,
                        sizeBytes = item.sizeBytes,
                        lastModifiedMs = item.lastModifiedMs,
                        sha256 = localSha,
                        remoteStoredPath = remotePath,
                        deletedLocally = wasDeleted,
                    )
                )
            } catch (e: Exception) {
                failed++
                logEvent(rule, item.relativePath, BackupLogStatus.FAILED, e.message ?: "Upload failed")
            }
        }

        val summary = RuleSyncSummary(
            ruleId = rule.id,
            ruleName = rule.name,
            uploaded = uploaded,
            duplicates = duplicates,
            deletedLocal = deletedLocal,
            skippedAlreadySynced = skippedAlreadySynced,
            failed = failed,
        )
        db.backupRuleDao().updateSyncStatus(rule.id, System.currentTimeMillis(), summary.toDisplayString())
        summary
    }

    private suspend fun uploadItem(
        baseUrl: String,
        token: String,
        rule: BackupRuleEntity,
        item: LocalDocumentItem,
        localSha: String,
        deviceId: String,
        maxSingleUploadBytes: Long,
        chunkSizeBytes: Long,
    ) = if (item.sizeBytes <= maxSingleUploadBytes) {
        api.uploadDirect(
            baseUrl = baseUrl,
            token = token,
            destinationId = rule.destinationId,
            filename = item.filename,
            relativePath = item.relativePath,
            sha256 = localSha,
            sizeBytes = item.sizeBytes,
            modifiedAtSec = if (item.lastModifiedMs > 0) item.lastModifiedMs / 1000.0 else null,
            deviceId = deviceId,
            openStream = {
                context.contentResolver.openInputStream(item.uri)
                    ?: throw IOException("Cannot open file stream for ${item.filename}")
            },
        )
    } else {
        uploadChunkedItem(
            baseUrl = baseUrl,
            token = token,
            rule = rule,
            item = item,
            localSha = localSha,
            deviceId = deviceId,
            defaultChunkSize = chunkSizeBytes,
        )
    }

    private suspend fun uploadChunkedItem(
        baseUrl: String,
        token: String,
        rule: BackupRuleEntity,
        item: LocalDocumentItem,
        localSha: String,
        deviceId: String,
        defaultChunkSize: Long,
    ) = run {
        val init = api.initChunkedUpload(
            baseUrl = baseUrl,
            token = token,
            request = InitUploadRequest(
                destinationId = rule.destinationId,
                filename = item.filename,
                relativePath = item.relativePath,
                expectedSize = item.sizeBytes,
                expectedSha256 = localSha,
                modifiedAt = if (item.lastModifiedMs > 0) item.lastModifiedMs / 1000.0 else null,
                deviceId = deviceId,
            ),
        )
        if (init.status == "already_backed_up" && init.safeToDelete) {
            return@run com.photobackup.app.data.remote.UploadResultDto(
                status = "duplicate",
                verified = true,
                safeToDelete = true,
                destinationId = rule.destinationId,
                sha256 = localSha,
                sizeBytes = item.sizeBytes,
                storedPath = init.storedPath.orEmpty(),
            )
        }
        val uploadId = init.uploadId ?: throw IOException("Server did not return an upload_id.")
        val chunkBytes = init.chunkSizeBytes.coerceIn(256 * 1024L, defaultChunkSize.coerceAtLeast(1024 * 1024L)).toInt()
        val buffer = ByteArray(chunkBytes)
        var offset = 0L

        context.contentResolver.openInputStream(item.uri)?.use { stream ->
            while (true) {
                val read = readFully(stream, buffer)
                if (read <= 0) break
                api.uploadChunk(
                    baseUrl = baseUrl,
                    token = token,
                    uploadId = uploadId,
                    offset = offset,
                    chunkBytes = buffer,
                    length = read,
                )
                offset += read
            }
        } ?: throw IOException("Cannot open file stream for ${item.filename}")

        api.completeChunkedUpload(baseUrl, token, uploadId)
    }

    private fun readFully(stream: java.io.InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val count = stream.read(buffer, total, buffer.size - total)
            if (count == -1) break
            total += count
        }
        return total
    }

    private fun collectDocuments(
        dir: DocumentFile,
        prefix: String,
        recursive: Boolean,
    ): List<LocalDocumentItem> {
        val result = mutableListOf<LocalDocumentItem>()
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            if (BackupSafetyRules.shouldSkipFilename(name)) continue
            if (child.isDirectory) {
                if (recursive) {
                    val nextPrefix = BackupSafetyRules.buildRelativePath(prefix, name)
                    result += collectDocuments(child, nextPrefix, recursive = true)
                }
            } else if (child.isFile) {
                result += LocalDocumentItem(
                    uri = child.uri,
                    filename = name,
                    relativePath = BackupSafetyRules.buildRelativePath(prefix, name),
                    sizeBytes = child.length(),
                    lastModifiedMs = child.lastModified(),
                )
            }
        }
        return result
    }

    private fun computeSha256(resolver: ContentResolver, uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        resolver.openInputStream(uri)?.use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        } ?: throw IOException("Unable to read file for SHA-256 calculation.")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    private fun deleteDocumentSafely(uri: Uri): Boolean {
        // 1. Standard SAF deletion (works when provider grants write/delete on this item)
        val deletedViaContract = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
        if (deletedViaContract) return true

        // 2. DocumentFile fallback
        val deletedViaDocFile = runCatching {
            DocumentFile.fromSingleUri(context, uri)?.delete() == true
        }.getOrDefault(false)
        if (deletedViaDocFile) return true

        // 3. Direct filesystem fallback when All Files Access (MANAGE_EXTERNAL_STORAGE) is granted
        if (!hasAllFilesAccess()) return false
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return false
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
        val resolvedPath = BackupSafetyRules.resolveExternalStoragePath(docId, primaryRoot) ?: return false

        val file = File(resolvedPath)
        if (!file.exists() || !file.isFile) return false
        val deletedDirectly = runCatching { file.delete() }.getOrDefault(false)
        if (deletedDirectly) {
            // Notify MediaStore so Gallery apps immediately drop the deleted photo
            runCatching {
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)
            }
        }
        return deletedDirectly
    }

    private suspend fun logEvent(
        rule: BackupRuleEntity,
        filename: String,
        status: BackupLogStatus,
        message: String,
    ) {
        db.backupLogDao().insert(
            BackupLogEntity(
                ruleId = rule.id,
                ruleName = rule.name,
                filename = filename,
                status = status,
                message = message,
            )
        )
    }
}
