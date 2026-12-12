package com.photobackup.tv.dream

import android.service.dreams.DreamService
import com.photobackup.tv.R
import com.photobackup.tv.data.TvPrefs

/**
 * System Google TV / Android TV Screensaver (DreamService).
 *
 * Activate on Google TV via ADB:
 *   adb shell settings put secure screensaver_enabled 1
 *   adb shell settings put secure screensaver_components com.photobackup.tv/.dream.PhotoDreamService
 */
class PhotoDreamService : DreamService() {

    private var controller: SlideshowController? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        setContentView(R.layout.view_slideshow)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val settings = TvPrefs(this).load()
        val root = findViewById<android.view.View>(R.id.slideshowRoot)
        controller = SlideshowController(root, settings).also { it.start() }
    }

    override fun onDreamingStopped() {
        controller?.stop()
        controller = null
        super.onDreamingStopped()
    }
}
