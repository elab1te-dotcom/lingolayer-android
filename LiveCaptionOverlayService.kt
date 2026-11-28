package com.lingolayer.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import kotlin.math.roundToInt

class LiveCaptionOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: ComposeView
    private lateinit var windowLayoutParams: WindowManager.LayoutParams

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var webSocket: WebSocket? = null

    private var originalLine by mutableStateOf("Listening to video audio...")
    private var translatedLine by mutableStateOf("")
    private var sourceLanguage by mutableStateOf("auto")
    private var targetLanguage by mutableStateOf("en")

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        attachFloatingOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, -1) ?: -1
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_DATA_INTENT)
        }

        sourceLanguage = intent?.getStringExtra(EXTRA_SOURCE_LANG) ?: "auto"
        targetLanguage = intent?.getStringExtra(EXTRA_TARGET_LANG) ?: "en"

        if (resultCode != -1 && data != null) {
            val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
            connectTranscriptionSocket()
            startAudioPlaybackCapture()
        }
        return START_NOT_STICKY
    }

    private fun attachFloatingOverlay() {
        windowLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 140
        }

        overlayView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@LiveCaptionOverlayService)
            setViewTreeSavedStateRegistryOwner(this@LiveCaptionOverlayService)
            setContent {
                Column(
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 380.dp)
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                windowLayoutParams.x += dragAmount.x.roundToInt()
                                windowLayoutParams.y -= dragAmount.y.roundToInt()
                                windowManager.updateViewLayout(overlayView, windowLayoutParams)
                            }
                        }
                        .background(Color(0xD90E1116), RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = "$sourceLanguage -> $targetLanguage",
                        color = Color(0xFF93C5FD),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    if (translatedLine.isNotBlank()) {
                        Text(
                            text = translatedLine,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 23.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                    Text(
                        text = originalLine,
                        color = Color(0xCCCBD5E1),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }
        windowManager.addView(overlayView, windowLayoutParams)
    }

    private fun connectTranscriptionSocket() {
        val client = OkHttpClient()
        val request = Request.Builder()
            .url("wss://ais-pre-zgdypkgog6co5chyiejyrw-128629057281.asia-east1.run.app/ws/transcribe")
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val cfg = JSONObject().apply {
                    put("type", "config")
                    put("sourceLang", sourceLanguage)
                    put("targetLang", targetLanguage)
                }
                ws.send(cfg.toString())
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val json = JSONObject(text)
                when (json.optString("type")) {
                    "interim" -> originalLine = json.optString("text")
                    "interim_translation" -> {
                        originalLine = json.optString("original")
                        translatedLine = json.optString("translated")
                    }
                    "transcript" -> originalLine = json.optString("text")
                    "translation" -> {
                        originalLine = json.optString("original")
                        translatedLine = json.optString("translated")
                    }
                    "error" -> translatedLine = json.optString("message")
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun startAudioPlaybackCapture() {
        val projection = mediaProjection ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val bufferSize = AudioRecord.getMinBufferSize(
            16000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ) * 2

        audioRecord = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(config)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .build()

        audioRecord?.startRecording()

        serviceScope.launch {
            val pcmBuffer = ByteArray(3200)
            while (isActive) {
                val read = audioRecord?.read(pcmBuffer, 0, pcmBuffer.size) ?: 0
                if (read > 0) {
                    val encoded = Base64.encodeToString(pcmBuffer, 0, read, Base64.NO_WRAP)
                    val payload = JSONObject().apply {
                        put("type", "audio")
                        put("audio", encoded)
                    }
                    webSocket?.send(payload.toString())
                }
            }
        }
    }

    private fun startForegroundNotification() {
        val channelId = "lingolayer_overlay_channel"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Live Video Captions", NotificationManager.IMPORTANCE_LOW)
        )
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("LingoLayer Overlay Active")
            .setContentText("Transcribing and translating playing video audio")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1042, notification)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        audioRecord?.stop()
        audioRecord?.release()
        mediaProjection?.stop()
        webSocket?.close(1000, "Service stopped")
        if (::overlayView.isInitialized) windowManager.removeView(overlayView)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA_INTENT = "data_intent"
        const val EXTRA_SOURCE_LANG = "source_lang"
        const val EXTRA_TARGET_LANG = "target_lang"
    }
}
