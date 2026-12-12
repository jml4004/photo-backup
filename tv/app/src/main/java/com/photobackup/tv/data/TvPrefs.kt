package com.photobackup.tv.data

import android.content.Context

data class TvSettings(
    val serverUrl: String = "",
    val apiToken: String = "",
    val destinationId: String = "jellyfin-photos",
    val slideIntervalSec: Int = 20,
    val order: String = "random",
    val showClock: Boolean = true,
    val showPhotoDate: Boolean = true,
    val kenBurns: Boolean = true,
    val fillScreen: Boolean = false,
    val favoritesOnly: Boolean = false,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && apiToken.isNotBlank() && destinationId.isNotBlank()
}

class TvPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "photo_backup_tv_prefs",
        Context.MODE_PRIVATE,
    )

    fun load(): TvSettings = TvSettings(
        serverUrl = prefs.getString(KEY_SERVER_URL, "") ?: "",
        apiToken = prefs.getString(KEY_API_TOKEN, "") ?: "",
        destinationId = prefs.getString(KEY_DESTINATION_ID, "jellyfin-photos") ?: "jellyfin-photos",
        slideIntervalSec = prefs.getInt(KEY_SLIDE_INTERVAL, 20).coerceIn(5, 300),
        order = prefs.getString(KEY_ORDER, "random") ?: "random",
        showClock = prefs.getBoolean(KEY_SHOW_CLOCK, true),
        showPhotoDate = prefs.getBoolean(KEY_SHOW_PHOTO_DATE, true),
        kenBurns = prefs.getBoolean(KEY_KEN_BURNS, true),
        fillScreen = prefs.getBoolean(KEY_FILL_SCREEN, false),
        favoritesOnly = prefs.getBoolean(KEY_FAVORITES_ONLY, false),
    )

    fun save(settings: TvSettings) {
        prefs.edit()
            .putString(KEY_SERVER_URL, settings.serverUrl.trim().trimEnd('/'))
            .putString(KEY_API_TOKEN, settings.apiToken.trim())
            .putString(KEY_DESTINATION_ID, settings.destinationId.trim())
            .putInt(KEY_SLIDE_INTERVAL, settings.slideIntervalSec.coerceIn(5, 300))
            .putString(KEY_ORDER, if (settings.order == "newest") "newest" else "random")
            .putBoolean(KEY_SHOW_CLOCK, settings.showClock)
            .putBoolean(KEY_SHOW_PHOTO_DATE, settings.showPhotoDate)
            .putBoolean(KEY_KEN_BURNS, settings.kenBurns)
            .putBoolean(KEY_FILL_SCREEN, settings.fillScreen)
            .putBoolean(KEY_FAVORITES_ONLY, settings.favoritesOnly)
            .apply()
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_DESTINATION_ID = "destination_id"
        private const val KEY_SLIDE_INTERVAL = "slide_interval_sec"
        private const val KEY_ORDER = "order"
        private const val KEY_SHOW_CLOCK = "show_clock"
        private const val KEY_SHOW_PHOTO_DATE = "show_photo_date"
        private const val KEY_KEN_BURNS = "ken_burns"
        private const val KEY_FILL_SCREEN = "fill_screen"
        private const val KEY_FAVORITES_ONLY = "favorites_only"
    }
}
