package com.photobackup.tv.dream

import android.graphics.Bitmap
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import com.photobackup.tv.R
import com.photobackup.tv.data.PhotoDateFormatter
import com.photobackup.tv.data.TvApiClient
import com.photobackup.tv.data.TvPhotoDto
import com.photobackup.tv.data.TvSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Drives the living-room photo slideshow inside either PhotoDreamService or PreviewActivity.
 */
class SlideshowController(
    private val rootView: View,
    private val settings: TvSettings,
    private val api: TvApiClient = TvApiClient(),
) {
    private val slotA: FrameLayout = rootView.findViewById(R.id.slotA)
    private val backdropA: ImageView = rootView.findViewById(R.id.backdropA)
    private val photoA: ImageView = rootView.findViewById(R.id.photoA)

    private val slotB: FrameLayout = rootView.findViewById(R.id.slotB)
    private val backdropB: ImageView = rootView.findViewById(R.id.backdropB)
    private val photoB: ImageView = rootView.findViewById(R.id.photoB)

    private val bottomScrim: View = rootView.findViewById(R.id.bottomScrim)
    private val overlayContainer: LinearLayout = rootView.findViewById(R.id.overlayContainer)
    private val clockText: TextClock = rootView.findViewById(R.id.clockText)
    private val dateText: TextView = rootView.findViewById(R.id.dateText)
    private val statusText: TextView = rootView.findViewById(R.id.statusText)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loopJob: Job? = null
    private var skipSignal: CompletableDeferred<Unit>? = null

    private var showingSlotA = false
    private var slideCount = 0
    private var currentBitmapsA: DecodedSlide? = null
    private var currentBitmapsB: DecodedSlide? = null

    fun start() {
        applyStaticPreferences()

        if (!settings.isConfigured) {
            statusText.visibility = View.VISIBLE
            statusText.text = "Open Photo Backup TV to enter your Ubuntu server URL, token, and destination."
            return
        }

        loopJob?.cancel()
        loopJob = scope.launch { runSlideshowLoop() }
    }

    fun skipToNext() {
        skipSignal?.complete(Unit)
    }

    fun stop() {
        loopJob?.cancel()
        scope.cancel()
        photoA.setImageDrawable(null)
        backdropA.setImageDrawable(null)
        photoB.setImageDrawable(null)
        backdropB.setImageDrawable(null)
        recycleSlide(currentBitmapsA)
        recycleSlide(currentBitmapsB)
        currentBitmapsA = null
        currentBitmapsB = null
    }

    private fun applyStaticPreferences() {
        val scaleType = if (settings.fillScreen) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        photoA.scaleType = scaleType
        photoB.scaleType = scaleType
        backdropA.visibility = if (settings.fillScreen) View.GONE else View.VISIBLE
        backdropB.visibility = if (settings.fillScreen) View.GONE else View.VISIBLE

        clockText.visibility = if (settings.showClock) View.VISIBLE else View.GONE
        dateText.visibility = if (settings.showPhotoDate) View.VISIBLE else View.GONE
        bottomScrim.visibility = if (settings.showClock || settings.showPhotoDate) View.VISIBLE else View.GONE
    }

    private suspend fun runSlideshowLoop() {
        val queue = ArrayDeque<TvPhotoDto>()
        var consecutiveFailures = 0

        while (scope.isActive) {
            if (queue.isEmpty()) {
                val fetched = runCatching {
                    api.listPhotos(
                        baseUrl = settings.serverUrl,
                        token = settings.apiToken,
                        destinationId = settings.destinationId,
                        order = settings.order,
                        limit = 80,
                        favoritesOnly = settings.favoritesOnly,
                    )
                }

                val list = fetched.getOrNull()
                if (list.isNullOrEmpty()) {
                    consecutiveFailures++
                    val errText = fetched.exceptionOrNull()?.message
                    if (slideCount == 0) {
                        statusText.visibility = View.VISIBLE
                        statusText.text = if (errText != null) {
                            "Waiting for Ubuntu server...\n($errText)"
                        } else {
                            "No photos indexed yet in '${settings.destinationId}'."
                        }
                    }
                    delay((consecutiveFailures * 5_000L).coerceAtMost(30_000L))
                    continue
                }
                consecutiveFailures = 0
                queue.addAll(list)
            }

            val nextPhoto = queue.removeFirst()
            val decoded = loadSlide(nextPhoto)
            if (decoded == null) {
                // Skip unreadable image smoothly without stalling
                delay(250L)
                continue
            }

            displaySlide(nextPhoto, decoded)

            val signal = CompletableDeferred<Unit>()
            skipSignal = signal
            withTimeoutOrNull(settings.slideIntervalSec * 1000L) {
                signal.await()
            }
            skipSignal = null
        }
    }

    private suspend fun loadSlide(photo: TvPhotoDto): DecodedSlide? = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = api.fetchPhotoBytes(settings.serverUrl, settings.apiToken, photo.contentUrl)
            val width = rootView.width.takeIf { it > 0 } ?: 1920
            val height = rootView.height.takeIf { it > 0 } ?: 1080
            ImageLoader.decodeForTv(bytes, maxWidth = width.coerceAtMost(1920), maxHeight = height.coerceAtMost(1080))
        }.getOrNull()
    }

    private fun displaySlide(photo: TvPhotoDto, decoded: DecodedSlide) {
        statusText.visibility = View.GONE
        slideCount++

        val useSlotA = !showingSlotA
        showingSlotA = useSlotA

        val incomingSlot = if (useSlotA) slotA else slotB
        val outgoingSlot = if (useSlotA) slotB else slotA
        val incomingPhoto = if (useSlotA) photoA else photoB
        val incomingBackdrop = if (useSlotA) backdropA else backdropB

        val oldBitmapsToRecycle = if (useSlotA) currentBitmapsA else currentBitmapsB
        if (useSlotA) currentBitmapsA = decoded else currentBitmapsB = decoded

        incomingPhoto.animate().cancel()
        incomingSlot.animate().cancel()
        outgoingSlot.animate().cancel()

        incomingPhoto.scaleX = 1.0f
        incomingPhoto.scaleY = 1.0f
        incomingPhoto.setImageBitmap(decoded.foreground)
        incomingBackdrop.setImageBitmap(decoded.ambientBackdrop)
        incomingSlot.bringToFront()
        bottomScrim.bringToFront()
        overlayContainer.bringToFront()

        // Cross-fade transition
        incomingSlot.alpha = 0f
        incomingSlot.animate()
            .alpha(1f)
            .setDuration(1100L)
            .withEndAction {
                outgoingSlot.alpha = 0f
                recycleSlide(oldBitmapsToRecycle)
            }
            .start()

        // Optional smooth Ken Burns subtle zoom
        if (settings.kenBurns) {
            incomingPhoto.animate()
                .scaleX(1.06f)
                .scaleY(1.06f)
                .setDuration(settings.slideIntervalSec * 1000L + 1200L)
                .setInterpolator(LinearInterpolator())
                .start()
        }

        // Update photo date + subtle OLED burn-in pixel shift
        if (settings.showPhotoDate) {
            val formatted = PhotoDateFormatter.formatPhotoDate(photo.relativePath, photo.modifiedAt)
            dateText.text = formatted
            dateText.visibility = if (formatted.isBlank()) View.GONE else View.VISIBLE
        }
        val shiftPx = ((slideCount % 5) - 2) * 4f
        overlayContainer.translationX = shiftPx
        overlayContainer.translationY = ((slideCount % 3) - 1) * 3f
    }

    private fun recycleSlide(slide: DecodedSlide?) {
        if (slide == null) return
        if (!slide.foreground.isRecycled) slide.foreground.recycle()
        if (!slide.ambientBackdrop.isRecycled) slide.ambientBackdrop.recycle()
    }
}
