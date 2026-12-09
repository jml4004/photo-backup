package com.photobackup.app.data.remote

import com.photobackup.app.data.local.NetworkMode
import com.photobackup.app.data.local.ServerProfileEntity

/**
 * Current device connectivity snapshot, injected so EndpointResolver is pure and unit-testable.
 */
data class NetworkSnapshot(
    val isConnected: Boolean,
    val isWifi: Boolean,
    val isCellular: Boolean,
)

sealed class EndpointResolution {
    data class Ready(val baseUrl: String, val viaRemote: Boolean) : EndpointResolution()
    data class Blocked(val reason: String) : EndpointResolution()
}

/**
 * Resolves which URL (Local LAN vs Remote Internet) should be used for a server profile
 * based on the rule's NetworkMode and current connectivity.
 */
class EndpointResolver(
    private val probeReachable: suspend (baseUrl: String) -> Boolean,
) {
    suspend fun resolve(
        server: ServerProfileEntity,
        mode: NetworkMode,
        network: NetworkSnapshot,
    ): EndpointResolution {
        if (!network.isConnected) {
            return EndpointResolution.Blocked("Device is offline.")
        }

        val local = server.localUrl.trim().trimEnd('/')
        val remote = server.remoteUrl.trim().trimEnd('/')

        return when (mode) {
            NetworkMode.WIFI_ONLY_LOCAL -> {
                if (!network.isWifi) {
                    return EndpointResolution.Blocked("Rule requires Wi-Fi (Local LAN).")
                }
                if (local.isEmpty()) {
                    return EndpointResolution.Blocked("Server has no Local LAN URL configured.")
                }
                if (probeReachable(local)) {
                    EndpointResolution.Ready(local, viaRemote = false)
                } else {
                    EndpointResolution.Blocked("Local server ($local) is unreachable on this Wi-Fi.")
                }
            }

            NetworkMode.WIFI_ANY -> {
                if (!network.isWifi) {
                    return EndpointResolution.Blocked("Rule requires Wi-Fi.")
                }
                if (local.isNotEmpty() && probeReachable(local)) {
                    return EndpointResolution.Ready(local, viaRemote = false)
                }
                if (remote.isNotEmpty() && probeReachable(remote)) {
                    return EndpointResolution.Ready(remote, viaRemote = true)
                }
                EndpointResolution.Blocked("Neither local nor remote server URL is reachable.")
            }

            NetworkMode.WIFI_AND_CELLULAR_REMOTE -> {
                if (network.isWifi && local.isNotEmpty() && probeReachable(local)) {
                    return EndpointResolution.Ready(local, viaRemote = false)
                }
                if (remote.isNotEmpty() && probeReachable(remote)) {
                    return EndpointResolution.Ready(remote, viaRemote = true)
                }
                if (!network.isWifi && remote.isEmpty()) {
                    return EndpointResolution.Blocked(
                        "On cellular data, but no Remote Internet URL is configured for this server."
                    )
                }
                EndpointResolution.Blocked("Server is unreachable via both local and remote URLs.")
            }
        }
    }
}
