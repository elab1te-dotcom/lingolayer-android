package com.lingolayer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.lingolayer.overlay.LiveCaptionOverlayService

class MainActivity : ComponentActivity() {

    private var selectedSourceLang by mutableStateOf("auto")
    private var selectedTargetLang by mutableStateOf("en")

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchProjectionOrOverlay()
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, LiveCaptionOverlayService::class.java).apply {
                putExtra(LiveCaptionOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(LiveCaptionOverlayService.EXTRA_DATA_INTENT, result.data)
                putExtra(LiveCaptionOverlayService.EXTRA_SOURCE_LANG, selectedSourceLang)
                putExtra(LiveCaptionOverlayService.EXTRA_TARGET_LANG, selectedTargetLang)
            }
            startForegroundService(serviceIntent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val targets = listOf("en" to "English", "es" to "Spanish", "ja" to "Japanese", "fr" to "French", "ko" to "Korean")

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("LingoLayer Overlay", style = MaterialTheme.typography.headlineMedium)
                        Text("Translate playing video audio into live captions floating over any app.")

                        Text("Target Language", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            targets.forEach { (code, label) ->
                                FilterChip(
                                    selected = selectedTargetLang == code,
                                    onClick = { selectedTargetLang = code },
                                    label = { Text(label) }
                                )
                            }
                        }

                        Button(onClick = { launchOverlayFlow() }) {
                            Text("Start Real-Time Video Overlay")
                        }
                        OutlinedButton(onClick = {
                            stopService(Intent(this@MainActivity, LiveCaptionOverlayService::class.java))
                        }) {
                            Text("Stop Overlay")
                        }
                    }
                }
            }
        }
    }

    private fun launchOverlayFlow() {
        val hasAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasAudio) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        launchProjectionOrOverlay()
    }

    private fun launchProjectionOrOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }
}
