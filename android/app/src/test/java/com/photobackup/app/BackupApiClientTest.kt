package com.photobackup.app

import com.photobackup.app.data.remote.BackupApiClient
import com.photobackup.app.data.remote.CheckFileItemDto
import com.photobackup.app.data.remote.UpdateDestinationRequest
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

class BackupApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var api: BackupApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = BackupApiClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun checkAndDirectUploadParseServerResponses() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val sha = "1".repeat(64)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "results": [
                        {
                          "destination_id": "pictures",
                          "sha256": "$sha",
                          "relative_path": "IMG_1.jpg",
                          "status": "needs_upload",
                          "safe_to_delete": false,
                          "stored_path": null
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val checkResults = api.checkFiles(
            baseUrl = baseUrl,
            token = "pb_test",
            items = listOf(CheckFileItemDto("pictures", sha, "IMG_1.jpg", "IMG_1.jpg", 12)),
        )
        assertEquals(1, checkResults.size)
        assertEquals("needs_upload", checkResults[0].status)

        val req1 = server.takeRequest()
        assertEquals("Bearer pb_test", req1.getHeader("Authorization"))
        assertEquals("/api/v1/backups/check", req1.path)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "status": "uploaded",
                      "verified": true,
                      "safe_to_delete": true,
                      "destination_id": "pictures",
                      "sha256": "$sha",
                      "size_bytes": 12,
                      "stored_path": "/srv/pictures/2026/03/IMG_1.jpg"
                    }
                    """.trimIndent()
                )
        )

        val payload = "hello-photos".toByteArray()
        val uploaded = api.uploadDirect(
            baseUrl = baseUrl,
            token = "pb_test",
            destinationId = "pictures",
            filename = "IMG_1.jpg",
            relativePath = "IMG_1.jpg",
            sha256 = sha,
            sizeBytes = payload.size.toLong(),
            modifiedAtSec = 1700000000.0,
            deviceId = "Pixel_9",
            openStream = { ByteArrayInputStream(payload) },
        )

        assertEquals("uploaded", uploaded.status)
        assertTrue(uploaded.verified)
        assertTrue(uploaded.safeToDelete)
        assertEquals(sha, uploaded.sha256)
    }

    @Test
    fun updateAndDeleteDestinationSendPatchAndDeleteRequests() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "id": "pictures",
                      "name": "Home Pictures",
                      "path": "/home/jamal/Pictures",
                      "organize_by": "year_month",
                      "enabled": true,
                      "file_count": 42,
                      "total_bytes": 1024000
                    }
                    """.trimIndent()
                )
        )

        val updated = api.updateDestination(
            baseUrl = baseUrl,
            token = "pb_test",
            destinationId = "pictures",
            request = UpdateDestinationRequest(
                name = "Home Pictures",
                path = "/home/jamal/Pictures",
                organizeBy = "year_month",
                enabled = true,
            ),
        )
        assertEquals("Home Pictures", updated.name)
        assertEquals("/home/jamal/Pictures", updated.path)

        val patchReq = server.takeRequest()
        assertEquals("PATCH", patchReq.method)
        assertEquals("/api/v1/destinations/pictures", patchReq.path)
        assertEquals("Bearer pb_test", patchReq.getHeader("Authorization"))

        server.enqueue(MockResponse().setResponseCode(204))
        api.deleteDestination(baseUrl = baseUrl, token = "pb_test", destinationId = "pictures")

        val delReq = server.takeRequest()
        assertEquals("DELETE", delReq.method)
        assertEquals("/api/v1/destinations/pictures", delReq.path)
    }

    @Test
    fun listDestinationPhotosParsesPaginatedGalleryResponse() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "destination_id": "jellyfin-photos",
                      "total_count": 120,
                      "offset": 0,
                      "limit": 60,
                      "photos": [
                        {
                          "id": 9,
                          "destination_id": "jellyfin-photos",
                          "filename": "IMG_9.jpg",
                          "relative_path": "2026/12/11/IMG_9.jpg",
                          "size_bytes": 2048000,
                          "modified_at": 1765450000.0,
                          "content_url": "/api/v1/backups/files/9/content",
                          "thumbnail_url": "/api/v1/backups/files/9/thumbnail"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val resp = api.listDestinationPhotos(
            baseUrl = baseUrl,
            token = "pb_test",
            destinationId = "jellyfin-photos",
            order = "newest",
            limit = 60,
            offset = 0,
            includeVideos = true,
            mediaFilter = "all",
            favoritesOnly = false,
            year = 2026,
            query = "IMG",
        )
        assertEquals(120, resp.totalCount)
        assertEquals(1, resp.photos.size)
        assertEquals("/api/v1/backups/files/9/thumbnail", resp.photos[0].thumbnailUrl)
        val req = server.takeRequest()
        assertEquals(
            "/api/v1/destinations/jellyfin-photos/photos?order=newest&limit=60&offset=0&include_videos=true&media_filter=all&favorites_only=false&year=2026&query=IMG",
            req.path,
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id": 9, "is_favorite": true}""")
        )
        val fav = api.setFileFavorite(baseUrl, "pb_test", 9L, true)
        assertTrue(fav.isFavorite)
        assertEquals("PUT", server.takeRequest().method)
    }
}
