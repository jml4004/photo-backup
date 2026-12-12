package com.photobackup.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

@Serializable
data class TvDestinationDto(
    val id: String,
    val name: String,
    val path: String = "",
    @SerialName("file_count") val fileCount: Int = 0,
    val enabled: Boolean = true,
)

@Serializable
data class TvDestinationsResponse(
    val destinations: List<TvDestinationDto>,
)

@Serializable
data class TvPhotoDto(
    val id: Long,
    @SerialName("destination_id") val destinationId: String,
    val filename: String,
    @SerialName("relative_path") val relativePath: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("modified_at") val modifiedAt: Double? = null,
    @SerialName("content_url") val contentUrl: String,
)

@Serializable
data class TvPhotosResponse(
    @SerialName("destination_id") val destinationId: String,
    val photos: List<TvPhotoDto>,
)

object PhotoDateFormatter {
    private val pathDateRegex = Regex("""(?:^|/)(199\d|20\d{2})/(0[1-9]|1[0-2])(?:/(0[1-9]|[12]\d|3[01]))?(?:/|$)""")

    fun formatPhotoDate(
        relativePath: String,
        modifiedAtSec: Double?,
        locale: Locale = Locale.US,
    ): String {
        val match = pathDateRegex.find(relativePath)
        if (match != null) {
            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val dayStr = match.groupValues[3]
            val parsed = if (dayStr.isNotEmpty()) {
                parseUtcDate("$year-${"%02d".format(month)}-${dayStr}", "yyyy-MM-dd")
            } else {
                parseUtcDate("$year-${"%02d".format(month)}-01", "yyyy-MM-dd")
            }
            if (parsed != null) {
                val pattern = if (dayStr.isNotEmpty()) "MMMM d, yyyy" else "MMMM yyyy"
                return formatUtcDate(parsed, pattern, locale)
            }
        }
        if (modifiedAtSec != null && modifiedAtSec > 0.0) {
            val date = Date((modifiedAtSec * 1000.0).toLong())
            return formatUtcDate(date, "MMMM d, yyyy", locale)
        }
        return ""
    }

    private fun parseUtcDate(value: String, pattern: String): Date? = runCatching {
        SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }.parse(value)
    }.getOrNull()

    private fun formatUtcDate(date: Date, pattern: String, locale: Locale): String =
        SimpleDateFormat(pattern, locale).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(date)
}

class TvApiClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun listDestinations(baseUrl: String, token: String): List<TvDestinationDto> =
        withContext(Dispatchers.IO) {
            val clean = baseUrl.trim().trimEnd('/')
            val req = Request.Builder()
                .url("$clean/api/v1/destinations")
                .header("Authorization", "Bearer ${token.trim()}")
                .get()
                .build()
            executeJson<TvDestinationsResponse>(req).destinations
        }

    suspend fun listPhotos(
        baseUrl: String,
        token: String,
        destinationId: String,
        order: String = "random",
        limit: Int = 50,
        favoritesOnly: Boolean = false,
    ): List<TvPhotoDto> = withContext(Dispatchers.IO) {
        val clean = baseUrl.trim().trimEnd('/')
        val url = "$clean/api/v1/destinations/$destinationId/photos"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("order", if (order == "newest") "newest" else "random")
            .addQueryParameter("limit", limit.coerceIn(1, 200).toString())
            .apply {
                if (favoritesOnly) {
                    addQueryParameter("favorites_only", "true")
                }
            }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .get()
            .build()
        executeJson<TvPhotosResponse>(req).photos
    }

    suspend fun fetchPhotoBytes(baseUrl: String, token: String, contentUrl: String): ByteArray =
        withContext(Dispatchers.IO) {
            val clean = baseUrl.trim().trimEnd('/')
            val fullUrl = if (contentUrl.startsWith("http://") || contentUrl.startsWith("https://")) {
                contentUrl
            } else {
                "$clean/${contentUrl.trimStart('/')}"
            }
            val req = Request.Builder()
                .url(fullUrl)
                .header("Authorization", "Bearer ${token.trim()}")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}: ${resp.message}")
                }
                resp.body?.bytes() ?: throw IOException("Empty response body")
            }
        }

    private inline fun <reified T> executeJson(request: Request): T {
        httpClient.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}: ${raw.ifBlank { resp.message }}")
            }
            return json.decodeFromString(raw)
        }
    }
}
