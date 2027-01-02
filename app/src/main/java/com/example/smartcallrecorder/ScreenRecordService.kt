package com.example.smartcallrecorder

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var outputUri: Uri? = null
    private var legacyOutputFile: File? = null
    private var isStopping = false

    companion object {
        const val ACTION_START = "com.example.smartcallrecorder.ACTION_SCREEN_START"
        const val ACTION_STOP = "com.example.smartcallrecorder.ACTION_SCREEN_STOP"
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_DATA = "EXTRA_DATA"
        const val EXTRA_QUALITY = "EXTRA_QUALITY"
        const val EXTRA_FPS = "EXTRA_FPS"
        const val EXTRA_AUDIO = "EXTRA_AUDIO"
        const val CHANNEL_ID = "ScreenRecordChannel"
        const val NOTIFICATION_ID = 3001

        private val _isRecording = MutableStateFlow(false)
        val isRecordingFlow: StateFlow<Boolean> = _isRecording
        val isRecording: Boolean
            get() = _isRecording.value
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }
                val quality = intent.getStringExtra(EXTRA_QUALITY) ?: "1080p"
                val fps = intent.getIntExtra(EXTRA_FPS, 60)
                val recordAudio = intent.getBooleanExtra(EXTRA_AUDIO, true)

                if (resultCode == Activity.RESULT_OK && data != null && !isRecording) {
                    startRecording(resultCode, data, quality, fps, recordAudio)
                } else if (data == null) {
                    stopSelf()
                }
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(
        resultCode: Int,
        data: Intent,
        quality: String,
        fps: Int,
        recordAudio: Boolean
    ) {
        if (isRecording) return

        try {
            createNotificationChannel()
            val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    if (recordAudio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            } else 0

            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(quality, fps),
                foregroundType
            )

            val metrics = DisplayMetrics()
            val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)

            val targetShortSide = if (quality == "720p") 720f else 1080f
            val shortSide = minOf(metrics.widthPixels, metrics.heightPixels).toFloat()
            val scale = (targetShortSide / shortSide).coerceAtMost(1f)
            val rawWidth = (metrics.widthPixels * scale).toInt()
            val rawHeight = (metrics.heightPixels * scale).toInt()
            val width = (rawWidth - rawWidth % 2).coerceAtLeast(2)
            val height = (rawHeight - rawHeight % 2).coerceAtLeast(2)
            val selectedFps = if (fps == 30) 30 else 60
            val bitrate = when (quality) {
                "720p" -> if (selectedFps == 60) 6_000_000 else 4_000_000
                else -> if (selectedFps == 60) 12_000_000 else 8_000_000
            }

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "ScreenRec_${quality}_${selectedFps}fps_$timestamp.mp4"

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            mediaRecorder = recorder

            recorder.apply {
                if (recordAudio) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(
                            MediaStore.Video.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_MOVIES + "/SmartCallNote"
                        )
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    outputUri = contentResolver.insert(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        values
                    ) ?: error("Could not create the screen recording media entry")
                    val descriptor = contentResolver.openFileDescriptor(outputUri!!, "w")
                        ?: error("Could not open the screen recording output")
                    setOutputFile(descriptor.fileDescriptor)
                    outputDescriptor = descriptor
                } else {
                    @Suppress("DEPRECATION")
                    val moviesDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                        "SmartCallNote"
                    )
                    if (!moviesDir.exists() && !moviesDir.mkdirs()) {
                        error("Could not create Movies/SmartCallNote")
                    }
                    legacyOutputFile = File(moviesDir, fileName)
                    setOutputFile(legacyOutputFile!!.absolutePath)
                }

                setVideoSize(width, height)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (recordAudio) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(192000)
                    setAudioSamplingRate(48000)
                }
                setVideoEncodingBitRate(bitrate)
                setVideoFrameRate(selectedFps)
                prepare()
            }

            val projectionManager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
                ?: error("Screen capture permission was not granted")

            mediaProjection?.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopRecording()
                    }
                },
                Handler(Looper.getMainLooper())
            )

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "SmartCallNoteScreen",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface,
                null,
                null
            ) ?: error("Could not create the screen display")

            recorder.start()
            _isRecording.value = true
        } catch (e: Exception) {
            e.printStackTrace()
            stopRecording()
        }
    }

    private var outputDescriptor: android.os.ParcelFileDescriptor? = null

    private fun stopRecording() {
        if (isStopping) return
        isStopping = true
        val wasRecording = isRecording
        _isRecording.value = false

        try {
            if (wasRecording) mediaRecorder?.stop()
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            try { mediaRecorder?.reset() } catch (_: Exception) { }
            try { mediaRecorder?.release() } catch (_: Exception) { }
            mediaRecorder = null

            try { virtualDisplay?.release() } catch (_: Exception) { }
            virtualDisplay = null

            val projection = mediaProjection
            mediaProjection = null
            try { projection?.stop() } catch (_: Exception) { }

            try { outputDescriptor?.close() } catch (_: Exception) { }
            outputDescriptor = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val uri = outputUri
                if (uri != null) {
                    if (wasRecording) {
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        try { contentResolver.update(uri, values, null, null) }
                        catch (_: Exception) { contentResolver.delete(uri, null, null) }
                    } else {
                        try { contentResolver.delete(uri, null, null) } catch (_: Exception) { }
                    }
                }
            } else if (!wasRecording) {
                try { legacyOutputFile?.delete() } catch (_: Exception) { }
            }

            outputUri = null
            legacyOutputFile = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            isStopping = false
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screen Recording",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(quality: String, fps: Int): Notification {
        val stopIntent = Intent(this, ScreenRecordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            3001,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screen Recording ($quality • $fps FPS)")
            .setContentText("Saving video to Movies/SmartCallNote")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop Recording", stopPending)
            .build()
    }

    override fun onDestroy() {
        if (isRecording || mediaRecorder != null || mediaProjection != null) {
            stopRecording()
        }
        super.onDestroy()
    }
}
