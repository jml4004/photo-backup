package com.photobackup.app

import com.photobackup.app.data.local.NetworkMode
import com.photobackup.app.data.local.ServerProfileEntity
import com.photobackup.app.data.remote.EndpointResolution
import com.photobackup.app.data.remote.EndpointResolver
import com.photobackup.app.data.remote.NetworkSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointResolverTest {

    private val server = ServerProfileEntity(
        id = 1L,
        name = "Ubuntu",
        localUrl = "http://192.168.1.50:8000",
        remoteUrl = "https://backup.example.com",
        apiToken = "pb_secret",
    )

    @Test
    fun wifiOnlyLocal_blocksCellularEvenWhenRemoteConfigured() = runTest {
        val resolver = EndpointResolver { true }
        val result = resolver.resolve(
            server = server,
            mode = NetworkMode.WIFI_ONLY_LOCAL,
            network = NetworkSnapshot(isConnected = true, isWifi = false, isCellular = true),
        )
        assertTrue(result is EndpointResolution.Blocked)
    }

    @Test
    fun wifiOnlyLocal_usesLocalUrlOnHomeWifi() = runTest {
        val resolver = EndpointResolver { url -> url == "http://192.168.1.50:8000" }
        val result = resolver.resolve(
            server = server,
            mode = NetworkMode.WIFI_ONLY_LOCAL,
            network = NetworkSnapshot(isConnected = true, isWifi = true, isCellular = false),
        )
        assertTrue(result is EndpointResolution.Ready)
        val ready = result as EndpointResolution.Ready
        assertEquals("http://192.168.1.50:8000", ready.baseUrl)
        assertFalse(ready.viaRemote)
    }

    @Test
    fun wifiAny_fallsBackToRemoteWhenAwayFromHomeWifi() = runTest {
        val resolver = EndpointResolver { url -> url == "https://backup.example.com" }
        val result = resolver.resolve(
            server = server,
            mode = NetworkMode.WIFI_ANY,
            network = NetworkSnapshot(isConnected = true, isWifi = true, isCellular = false),
        )
        assertTrue(result is EndpointResolution.Ready)
        val ready = result as EndpointResolution.Ready
        assertEquals("https://backup.example.com", ready.baseUrl)
        assertTrue(ready.viaRemote)
    }

    @Test
    fun wifiAndCellular_usesRemoteOnCellularData() = runTest {
        val resolver = EndpointResolver { url -> url == "https://backup.example.com" }
        val result = resolver.resolve(
            server = server,
            mode = NetworkMode.WIFI_AND_CELLULAR_REMOTE,
            network = NetworkSnapshot(isConnected = true, isWifi = false, isCellular = true),
        )
        assertTrue(result is EndpointResolution.Ready)
        val ready = result as EndpointResolution.Ready
        assertEquals("https://backup.example.com", ready.baseUrl)
        assertTrue(ready.viaRemote)
    }

    @Test
    fun wifiAndCellular_prefersLocalWhenOnHomeWifi() = runTest {
        val resolver = EndpointResolver { true }
        val result = resolver.resolve(
            server = server,
            mode = NetworkMode.WIFI_AND_CELLULAR_REMOTE,
            network = NetworkSnapshot(isConnected = true, isWifi = true, isCellular = true),
        )
        assertTrue(result is EndpointResolution.Ready)
        val ready = result as EndpointResolution.Ready
        assertEquals("http://192.168.1.50:8000", ready.baseUrl)
        assertFalse(ready.viaRemote)
    }
}
