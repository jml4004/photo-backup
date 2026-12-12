package com.photobackup.app.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

class ApiException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String,
) : IOException("HTTP $statusCode [$errorCode]: $message")

/**
 * OkHttp-based client talking to the Python FastAPI Photo Backup Server.
 */
class BackupApiClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val probeClient: OkHttpClient = defaultProbeClient(),
    private val json: Json = defaultJson(),
) {
    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM = "application/octet-stream".toMediaType()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .build()

        fun defaultProbeClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .writeTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun probeHealth(baseUrl: String): Boolean = withContext(Dispatchers.IO) {
        val clean = baseUrl.trim().trimEnd('/')
        if (clean.isEmpty()) return@withContext false
        runCatching {
            val req = Request.Builder()
                .url("$clean/api/v1/health")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        }.getOrDefault(false)
    }

    suspend fun getServerInfo(baseUrl: String, token: String): ServerInfoResponse =
        withContext(Dispatchers.IO) {
            val req = authedBuilder(baseUrl, "/api/v1/server/info", token).get().build()
            executeJson(req)
        }

    suspend fun listDestinations(baseUrl: String, token: String): List<DestinationDto> =
        withContext(Dispatchers.IO) {
            val req = authedBuilder(baseUrl, "/api/v1/destinations", token).get().build()
            executeJson<DestinationsListResponse>(req).destinations
        }

    suspend fun createDestination(
        baseUrl: String,
        token: String,
        request: CreateDestinationRequest,
    ): DestinationDto = withContext(Dispatchers.IO) {
        val body = json.encodeToString(request).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/destinations", token).post(body).build()
        executeJson(req)
    }

    suspend fun updateDestination(
        baseUrl: String,
        token: String,
        destinationId: String,
        request: UpdateDestinationRequest,
    ): DestinationDto = withContext(Dispatchers.IO) {
        val body = json.encodeToString(request).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/destinations/$destinationId", token)
            .patch(body)
            .build()
        executeJson(req)
    }

    suspend fun deleteDestination(
        baseUrl: String,
        token: String,
        destinationId: String,
    ) = withContext(Dispatchers.IO) {
        val req = authedBuilder(baseUrl, "/api/v1/destinations/$destinationId", token)
            .delete()
            .build()
        executeNoContent(req)
    }

    suspend fun reindexDestination(
        baseUrl: String,
        token: String,
        destinationId: String,
    ): ReindexResponse = withContext(Dispatchers.IO) {
        val empty = ByteArray(0).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/destinations/$destinationId/reindex", token)
            .post(empty)
            .build()
        executeJson(req)
    }

    suspend fun listDestinationPhotos(
        baseUrl: String,
        token: String,
        destinationId: String,
        order: String = "newest",
        limit: Int = 60,
        offset: Int = 0,
        includeVideos: Boolean = true,
        mediaFilter: String = "all",
        favoritesOnly: Boolean = false,
        year: Int? = null,
        month: Int? = null,
        query: String? = null,
    ): DestinationPhotosResponse = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trim().trimEnd('/')}/api/v1/destinations/$destinationId/photos"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("order", if (order == "random") "random" else "newest")
            .addQueryParameter("limit", limit.coerceIn(1, 200).toString())
            .addQueryParameter("offset", offset.coerceAtLeast(0).toString())
            .addQueryParameter("include_videos", includeVideos.toString())
            .addQueryParameter("media_filter", mediaFilter)
            .addQueryParameter("favorites_only", favoritesOnly.toString())
            .apply {
                if (year != null) addQueryParameter("year", year.toString())
                if (month != null) addQueryParameter("month", month.toString())
                if (!query.isNullOrBlank()) addQueryParameter("query", query.trim())
            }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .get()
            .build()
        executeJson(req)
    }

    suspend fun setFileFavorite(
        baseUrl: String,
        token: String,
        fileId: Long,
        isFavorite: Boolean,
    ): FavoriteResponse = withContext(Dispatchers.IO) {
        val body = json.encodeToString(FavoriteRequest(isFavorite)).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/backups/files/$fileId/favorite", token)
            .put(body)
            .build()
        executeJson(req)
    }

    suspend fun getFileInfo(
        baseUrl: String,
        token: String,
        fileId: Long,
    ): RemoteFileInfoDto = withContext(Dispatchers.IO) {
        val req = authedBuilder(baseUrl, "/api/v1/backups/files/$fileId/info", token)
            .get()
            .build()
        executeJson(req)
    }

    suspend fun deleteRemoteFile(
        baseUrl: String,
        token: String,
        fileId: Long,
    ) = withContext(Dispatchers.IO) {
        val req = authedBuilder(baseUrl, "/api/v1/backups/files/$fileId", token)
            .delete()
            .build()
        executeNoContent(req)
    }

    suspend fun batchDeleteRemoteFiles(
        baseUrl: String,
        token: String,
        fileIds: List<Long>,
    ): BatchDeleteResponse = withContext(Dispatchers.IO) {
        val body = json.encodeToString(BatchDeleteRequest(fileIds)).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/backups/files/batch-delete", token)
            .post(body)
            .build()
        executeJson(req)
    }

    suspend fun downloadFileBytes(
        baseUrl: String,
        token: String,
        relativeOrAbsoluteUrl: String,
    ): ByteArray = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val fullUrl = if (
            relativeOrAbsoluteUrl.startsWith("http://") || relativeOrAbsoluteUrl.startsWith("https://")
        ) {
            relativeOrAbsoluteUrl
        } else {
            "$cleanBase/${relativeOrAbsoluteUrl.trimStart('/')}"
        }
        val req = Request.Builder()
            .url(fullUrl)
            .header("Authorization", "Bearer ${token.trim()}")
            .get()
            .build()
        httpClient.newCall(req).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "http_${response.code}", response.message)
            }
            response.body?.bytes() ?: throw IOException("Empty response body")
        }
    }

    suspend fun checkFiles(
        baseUrl: String,
        token: String,
        items: List<CheckFileItemDto>,
    ): List<CheckFileResultDto> = withContext(Dispatchers.IO) {
        val body = json.encodeToString(CheckFilesRequest(items)).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/backups/check", token).post(body).build()
        executeJson<CheckFilesResponse>(req).results
    }

    /**
     * Streams a single file directly via multipart/form-data without buffering it in RAM.
     */
    suspend fun uploadDirect(
        baseUrl: String,
        token: String,
        destinationId: String,
        filename: String,
        relativePath: String,
        sha256: String,
        sizeBytes: Long,
        modifiedAtSec: Double?,
        deviceId: String,
        openStream: () -> InputStream,
    ): UploadResultDto = withContext(Dispatchers.IO) {
        val streamingBody = object : RequestBody() {
            override fun contentType() = OCTET_STREAM
            override fun contentLength(): Long = sizeBytes
            override fun writeTo(sink: BufferedSink) {
                openStream().use { input ->
                    sink.writeAll(input.source())
                }
            }
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("destination_id", destinationId)
            .addFormDataPart("relative_path", relativePath)
            .addFormDataPart("sha256", sha256)
            .addFormDataPart("device_id", deviceId)
            .apply {
                if (modifiedAtSec != null) {
                    addFormDataPart("modified_at", modifiedAtSec.toString())
                }
            }
            .addFormDataPart("file", filename, streamingBody)
            .build()

        val req = authedBuilder(baseUrl, "/api/v1/backups/upload", token)
            .post(multipart)
            .build()
        executeJson(req)
    }

    suspend fun initChunkedUpload(
        baseUrl: String,
        token: String,
        request: InitUploadRequest,
    ): InitUploadResponse = withContext(Dispatchers.IO) {
        val body = json.encodeToString(request).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/backups/uploads/init", token).post(body).build()
        executeJson(req)
    }

    suspend fun getUploadSessionStatus(
        baseUrl: String,
        token: String,
        uploadId: String,
    ): UploadSessionStatusResponse = withContext(Dispatchers.IO) {
        val req = authedBuilder(baseUrl, "/api/v1/backups/uploads/$uploadId", token).get().build()
        executeJson(req)
    }

    suspend fun uploadChunk(
        baseUrl: String,
        token: String,
        uploadId: String,
        offset: Long,
        chunkBytes: ByteArray,
        length: Int = chunkBytes.size,
    ): ChunkAckResponse = withContext(Dispatchers.IO) {
        val url = "${baseUrl.trimEnd('/')}/api/v1/backups/uploads/$uploadId/chunk"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("offset", offset.toString())
            .build()

        val body = chunkBytes.toRequestBody(OCTET_STREAM, 0, length)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .put(body)
            .build()
        executeJson(req)
    }

    suspend fun completeChunkedUpload(
        baseUrl: String,
        token: String,
        uploadId: String,
    ): UploadResultDto = withContext(Dispatchers.IO) {
        val empty = ByteArray(0).toRequestBody(JSON_MEDIA_TYPE)
        val req = authedBuilder(baseUrl, "/api/v1/backups/uploads/$uploadId/complete", token)
            .post(empty)
            .build()
        executeJson(req)
    }

    private fun authedBuilder(baseUrl: String, path: String, token: String): Request.Builder {
        val clean = baseUrl.trim().trimEnd('/')
        return Request.Builder()
            .url("$clean$path")
            .header("Authorization", "Bearer ${token.trim()}")
    }

    private inline fun <reified T> executeJson(request: Request): T {
        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val parsed = runCatching { json.decodeFromString<ApiErrorEnvelope>(raw) }.getOrNull()
                val code = parsed?.error?.code ?: "http_${response.code}"
                val msg = parsed?.error?.message ?: raw.ifBlank { response.message }
                throw ApiException(response.code, code, msg)
            }
            return json.decodeFromString(raw)
        }
    }

    private fun executeNoContent(request: Request) {
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val raw = response.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<ApiErrorEnvelope>(raw) }.getOrNull()
                val code = parsed?.error?.code ?: "http_${response.code}"
                val msg = parsed?.error?.message ?: raw.ifBlank { response.message }
                throw ApiException(response.code, code, msg)
            }
        }
    }
}
