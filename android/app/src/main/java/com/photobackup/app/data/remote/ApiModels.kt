package com.photobackup.app.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorDetail? = null,
)

@Serializable
data class ApiErrorDetail(
    val code: String = "unknown_error",
    val message: String = "Unknown server error",
)

@Serializable
data class HealthResponse(
    val status: String,
    val version: String,
)

@Serializable
data class DiskUsageDto(
    val path: String? = null,
    @SerialName("total_bytes") val totalBytes: Long = 0,
    @SerialName("used_bytes") val usedBytes: Long = 0,
    @SerialName("free_bytes") val freeBytes: Long = 0,
)

@Serializable
data class ServerLimitsDto(
    @SerialName("max_single_upload_bytes") val maxSingleUploadBytes: Long = 52_428_800,
    @SerialName("chunk_size_bytes") val chunkSizeBytes: Long = 5_242_880,
    @SerialName("max_file_size_bytes") val maxFileSizeBytes: Long = 10_737_418_240,
    @SerialName("upload_session_ttl_hours") val uploadSessionTtlHours: Int = 24,
)

@Serializable
data class ServerStatsDto(
    @SerialName("destination_count") val destinationCount: Int = 0,
    @SerialName("backed_up_files") val backedUpFiles: Int = 0,
    @SerialName("backed_up_bytes") val backedUpBytes: Long = 0,
)

@Serializable
data class ServerInfoResponse(
    val name: String,
    val version: String,
    @SerialName("allow_dynamic_destinations") val allowDynamicDestinations: Boolean = true,
    val limits: ServerLimitsDto = ServerLimitsDto(),
    @SerialName("allowed_roots") val allowedRoots: List<DiskUsageDto> = emptyList(),
    val stats: ServerStatsDto = ServerStatsDto(),
)

@Serializable
data class DestinationDto(
    val id: String,
    val name: String,
    val path: String,
    @SerialName("organize_by") val organizeBy: String = "preserve_subpath",
    val enabled: Boolean = true,
    @SerialName("file_count") val fileCount: Int = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0,
    val disk: DiskUsageDto? = null,
)

@Serializable
data class DestinationsListResponse(
    val destinations: List<DestinationDto>,
)

@Serializable
data class CreateDestinationRequest(
    val id: String,
    val name: String,
    val path: String,
    @SerialName("organize_by") val organizeBy: String = "preserve_subpath",
    val enabled: Boolean = true,
)

@Serializable
data class UpdateDestinationRequest(
    val name: String? = null,
    val path: String? = null,
    @SerialName("organize_by") val organizeBy: String? = null,
    val enabled: Boolean? = null,
)

@Serializable
data class ReindexResponse(
    @SerialName("destination_id") val destinationId: String,
    val scanned: Int,
    @SerialName("newly_indexed") val newlyIndexed: Int,
    @SerialName("already_indexed") val alreadyIndexed: Int,
    val errors: Int,
)

@Serializable
data class CheckFileItemDto(
    @SerialName("destination_id") val destinationId: String,
    val sha256: String,
    val filename: String? = null,
    @SerialName("relative_path") val relativePath: String? = null,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
)

@Serializable
data class CheckFilesRequest(
    val files: List<CheckFileItemDto>,
)

@Serializable
data class CheckFileResultDto(
    @SerialName("destination_id") val destinationId: String,
    val sha256: String,
    @SerialName("relative_path") val relativePath: String = "",
    val status: String,
    @SerialName("safe_to_delete") val safeToDelete: Boolean = false,
    @SerialName("stored_path") val storedPath: String? = null,
)

@Serializable
data class CheckFilesResponse(
    val results: List<CheckFileResultDto>,
)

@Serializable
data class UploadResultDto(
    val status: String,
    val verified: Boolean = false,
    @SerialName("safe_to_delete") val safeToDelete: Boolean = false,
    @SerialName("destination_id") val destinationId: String,
    val sha256: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    @SerialName("stored_path") val storedPath: String,
)

@Serializable
data class InitUploadRequest(
    @SerialName("destination_id") val destinationId: String,
    val filename: String,
    @SerialName("relative_path") val relativePath: String? = null,
    @SerialName("expected_size") val expectedSize: Long,
    @SerialName("expected_sha256") val expectedSha256: String,
    @SerialName("modified_at") val modifiedAt: Double? = null,
    @SerialName("device_id") val deviceId: String? = null,
)

@Serializable
data class InitUploadResponse(
    val status: String,
    @SerialName("safe_to_delete") val safeToDelete: Boolean = false,
    @SerialName("upload_id") val uploadId: String? = null,
    val offset: Long = 0,
    @SerialName("chunk_size_bytes") val chunkSizeBytes: Long = 5_242_880,
    @SerialName("stored_path") val storedPath: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class ChunkAckResponse(
    @SerialName("upload_id") val uploadId: String,
    @SerialName("bytes_received") val bytesReceived: Long,
    @SerialName("expected_size") val expectedSize: Long,
    val complete: Boolean,
)

@Serializable
data class UploadSessionStatusResponse(
    @SerialName("upload_id") val uploadId: String,
    @SerialName("destination_id") val destinationId: String,
    val filename: String,
    @SerialName("bytes_received") val bytesReceived: Long,
    @SerialName("expected_size") val expectedSize: Long,
    @SerialName("expires_at") val expiresAt: String,
)

@Serializable
data class RemotePhotoDto(
    val id: Long,
    @SerialName("destination_id") val destinationId: String,
    val filename: String,
    @SerialName("relative_path") val relativePath: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val sha256: String = "",
    @SerialName("modified_at") val modifiedAt: Double? = null,
    @SerialName("uploaded_at") val uploadedAt: String = "",
    @SerialName("media_type") val mediaType: String = "image",
    @SerialName("is_favorite") val isFavorite: Boolean = false,
    @SerialName("content_url") val contentUrl: String,
    @SerialName("thumbnail_url") val thumbnailUrl: String = "",
)

@Serializable
data class DestinationPhotosResponse(
    @SerialName("destination_id") val destinationId: String,
    @SerialName("total_count") val totalCount: Int = 0,
    val offset: Int = 0,
    val limit: Int = 50,
    @SerialName("available_years") val availableYears: List<Int> = emptyList(),
    val photos: List<RemotePhotoDto> = emptyList(),
)

@Serializable
data class FavoriteRequest(
    @SerialName("is_favorite") val isFavorite: Boolean,
)

@Serializable
data class FavoriteResponse(
    val id: Long,
    @SerialName("is_favorite") val isFavorite: Boolean,
)

@Serializable
data class BatchDeleteRequest(
    @SerialName("file_ids") val fileIds: List<Long>,
)

@Serializable
data class BatchDeleteResponse(
    @SerialName("deleted_ids") val deletedIds: List<Long> = emptyList(),
)

@Serializable
data class RemoteFileInfoDto(
    val id: Long,
    @SerialName("destination_id") val destinationId: String,
    val filename: String,
    @SerialName("relative_path") val relativePath: String = "",
    @SerialName("stored_path") val storedPath: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val sha256: String = "",
    @SerialName("modified_at") val modifiedAt: Double? = null,
    @SerialName("uploaded_at") val uploadedAt: String = "",
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("media_type") val mediaType: String = "image",
    @SerialName("is_favorite") val isFavorite: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("camera_model") val cameraModel: String? = null,
)
