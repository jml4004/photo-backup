package com.photobackup.tv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.photobackup.tv.R
import com.photobackup.tv.data.TvPrefs
import com.photobackup.tv.dream.SlideshowController

/**
 * Full-screen slideshow preview launched directly from Settings (D-pad Right skips to next photo).
 */
class PreviewActivity : AppCompatActivity() {

    private var controller: SlideshowController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.view_slideshow)

        val settings = TvPrefs(this).load()
        val root = findViewById<android.view.View>(R.id.slideshowRoot)
        controller = SlideshowController(root, settings).also { it.start() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
            controller?.skipToNext()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        controller?.stop()
        controller = null
        super.onDestroy()
    }
}
