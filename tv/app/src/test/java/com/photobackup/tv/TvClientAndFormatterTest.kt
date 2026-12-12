package com.photobackup.tv

import com.photobackup.tv.data.PhotoDateFormatter
import com.photobackup.tv.data.TvApiClient
import com.photobackup.tv.dream.ImageLoader
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale

class TvClientAndFormatterTest {

    private lateinit var server: MockWebServer
    private lateinit var api: TvApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = TvApiClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun formatsDateFromOrganizedPathAndFallbackTimestamp() {
        assertEquals(
            "July 15, 2025",
            PhotoDateFormatter.formatPhotoDate("2025/07/15/IMG_001.jpg", null, Locale.US),
        )
        assertEquals(
            "March 2024",
            PhotoDateFormatter.formatPhotoDate("2024/03/IMG_002.jpg", null, Locale.US),
        )
        // 2026-01-05T12:00:00Z = 1767614400
        assertEquals(
            "January 5, 2026",
            PhotoDateFormatter.formatPhotoDate("loose.jpg", 1767614400.0, Locale.US),
        )
        assertEquals("", PhotoDateFormatter.formatPhotoDate("loose.jpg", null, Locale.US))
    }

    @Test
    fun calculatesDownsampleFactorForHighResPhonePhotos() {
        assertEquals(1, ImageLoader.calculateInSampleSize(1920, 1080, 1920, 1080))
        assertEquals(2, ImageLoader.calculateInSampleSize(4032, 3024, 1920, 1080))
        assertEquals(4, ImageLoader.calculateInSampleSize(8000, 6000, 1920, 1080))
    }

    @Test
    fun fetchesDestinationsPhotosAndPhotoBytesWithBearerAuth() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "destinations": [
                        {
                          "id": "jellyfin-photos",
                          "name": "Jellyfin Photos",
                          "path": "/media/jellyfin/Photo",
                          "file_count": 120,
                          "enabled": true
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val dests = api.listDestinations(baseUrl, "pb_tv_token")
        assertEquals(1, dests.size)
        assertEquals("jellyfin-photos", dests[0].id)
        assertEquals("Bearer pb_tv_token", server.takeRequest().getHeader("Authorization"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "destination_id": "jellyfin-photos",
                      "photos": [
                        {
                          "id": 7,
                          "destination_id": "jellyfin-photos",
                          "filename": "IMG_1.jpg",
                          "relative_path": "2025/07/15/IMG_1.jpg",
                          "size_bytes": 5,
                          "modified_at": 1752580800.0,
                          "content_url": "/api/v1/backups/files/7/content"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val photos = api.listPhotos(baseUrl, "pb_tv_token", "jellyfin-photos", order = "random", limit = 25)
        assertEquals(1, photos.size)
        assertEquals("/api/v1/backups/files/7/content", photos[0].contentUrl)
        val reqPhotos = server.takeRequest()
        assertEquals("/api/v1/destinations/jellyfin-photos/photos?order=random&limit=25", reqPhotos.path)

        val expectedBytes = byteArrayOf(1, 2, 3, 4, 5)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(expectedBytes))
        )

        val fetchedBytes = api.fetchPhotoBytes(baseUrl, "pb_tv_token", photos[0].contentUrl)
        assertArrayEquals(expectedBytes, fetchedBytes)
        val reqContent = server.takeRequest()
        assertEquals("/api/v1/backups/files/7/content", reqContent.path)
        assertEquals("Bearer pb_tv_token", reqContent.getHeader("Authorization"))
    }
}
