package com.photobackup.tv.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.photobackup.tv.R
import com.photobackup.tv.data.TvApiClient
import com.photobackup.tv.data.TvPrefs
import com.photobackup.tv.data.TvSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: TvPrefs
    private val api = TvApiClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var editServerUrl: EditText
    private lateinit var editApiToken: EditText
    private lateinit var editDestinationId: EditText
    private lateinit var txtStatus: TextView
    private lateinit var btnInterval: Button
    private lateinit var btnOrder: Button
    private lateinit var btnFitMode: Button
    private lateinit var btnToggleClock: Button
    private lateinit var btnToggleDate: Button
    private lateinit var btnToggleKenBurns: Button
    private lateinit var btnToggleFavoritesOnly: Button

    private val intervalChoices = listOf(10, 20, 30, 60, 120)
    private var currentSettings = TvSettings()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = TvPrefs(this)
        currentSettings = prefs.load()

        editServerUrl = findViewById(R.id.editServerUrl)
        editApiToken = findViewById(R.id.editApiToken)
        editDestinationId = findViewById(R.id.editDestinationId)
        txtStatus = findViewById(R.id.txtStatus)
        btnInterval = findViewById(R.id.btnInterval)
        btnOrder = findViewById(R.id.btnOrder)
        btnFitMode = findViewById(R.id.btnFitMode)
        btnToggleClock = findViewById(R.id.btnToggleClock)
        btnToggleDate = findViewById(R.id.btnToggleDate)
        btnToggleKenBurns = findViewById(R.id.btnToggleKenBurns)
        btnToggleFavoritesOnly = findViewById(R.id.btnToggleFavoritesOnly)

        editServerUrl.setText(currentSettings.serverUrl)
        editApiToken.setText(currentSettings.apiToken)
        editDestinationId.setText(currentSettings.destinationId)
        refreshOptionButtons()

        findViewById<Button>(R.id.btnTestAndPick).setOnClickListener {
            testConnectionAndPickDestination()
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            saveCurrentSettings()
            txtStatus.text = "Settings saved."
        }

        findViewById<Button>(R.id.btnPreview).setOnClickListener {
            val saved = saveCurrentSettings()
            if (!saved.isConfigured) {
                txtStatus.text = "Please fill in Server URL, API Token, and Destination ID first."
                return@setOnClickListener
            }
            startActivity(Intent(this, PreviewActivity::class.java))
        }

        btnInterval.setOnClickListener {
            val idx = intervalChoices.indexOf(currentSettings.slideIntervalSec)
            val next = intervalChoices[(idx + 1) % intervalChoices.size]
            currentSettings = currentSettings.copy(slideIntervalSec = next)
            refreshOptionButtons()
        }

        btnOrder.setOnClickListener {
            val nextOrder = if (currentSettings.order == "random") "newest" else "random"
            currentSettings = currentSettings.copy(order = nextOrder)
            refreshOptionButtons()
        }

        btnFitMode.setOnClickListener {
            currentSettings = currentSettings.copy(fillScreen = !currentSettings.fillScreen)
            refreshOptionButtons()
        }

        btnToggleClock.setOnClickListener {
            currentSettings = currentSettings.copy(showClock = !currentSettings.showClock)
            refreshOptionButtons()
        }

        btnToggleDate.setOnClickListener {
            currentSettings = currentSettings.copy(showPhotoDate = !currentSettings.showPhotoDate)
            refreshOptionButtons()
        }

        btnToggleKenBurns.setOnClickListener {
            currentSettings = currentSettings.copy(kenBurns = !currentSettings.kenBurns)
            refreshOptionButtons()
        }

        btnToggleFavoritesOnly.setOnClickListener {
            currentSettings = currentSettings.copy(favoritesOnly = !currentSettings.favoritesOnly)
            refreshOptionButtons()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun saveCurrentSettings(): TvSettings {
        currentSettings = currentSettings.copy(
            serverUrl = editServerUrl.text.toString().trim().trimEnd('/'),
            apiToken = editApiToken.text.toString().trim(),
            destinationId = editDestinationId.text.toString().trim(),
        )
        prefs.save(currentSettings)
        return currentSettings
    }

    private fun refreshOptionButtons() {
        btnInterval.text = "Interval: ${currentSettings.slideIntervalSec}s"
        btnOrder.text = if (currentSettings.order == "random") "Order: Random" else "Order: Newest"
        btnFitMode.text = if (currentSettings.fillScreen) "Display: Fill Crop" else "Display: Fit + Blur"
        btnToggleClock.text = if (currentSettings.showClock) "Clock: ON" else "Clock: OFF"
        btnToggleDate.text = if (currentSettings.showPhotoDate) "Photo Date: ON" else "Photo Date: OFF"
        btnToggleKenBurns.text = if (currentSettings.kenBurns) "Smooth Zoom: ON" else "Smooth Zoom: OFF"
        btnToggleFavoritesOnly.text = if (currentSettings.favoritesOnly) {
            "Favorites Only: ON (Starred Photos)"
        } else {
            "Favorites Only: OFF (Show All Photos)"
        }
    }

    private fun testConnectionAndPickDestination() {
        val url = editServerUrl.text.toString().trim().trimEnd('/')
        val token = editApiToken.text.toString().trim()
        if (url.isBlank() || token.isBlank()) {
            txtStatus.text = "Enter both Server URL and Bearer API Token first."
            return
        }

        txtStatus.text = "Connecting to $url..."
        scope.launch {
            runCatching { api.listDestinations(url, token) }
                .onSuccess { destinations ->
                    if (destinations.isEmpty()) {
                        txtStatus.text = "Connected, but no destinations are configured on the server."
                        return@onSuccess
                    }
                    txtStatus.text = "Connected! Found ${destinations.size} destination(s)."
                    val labels = destinations.map { "${it.name} (${it.id}) — ${it.fileCount} files" }.toTypedArray()
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Choose Photo Destination")
                        .setItems(labels) { _, which ->
                            val picked = destinations[which]
                            editDestinationId.setText(picked.id)
                            saveCurrentSettings()
                            txtStatus.text = "Selected '${picked.name}' (${picked.fileCount} files) and saved."
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                .onFailure { err ->
                    txtStatus.text = "Connection failed: ${err.message}"
                }
        }
    }
}
