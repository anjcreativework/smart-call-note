package com.example.smartcallrecorder

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

class RecordingService : Service() {

    private var mediaRecorder: MediaRecorder? = null
    private var monitorThread: Thread? = null

    @Volatile private var keepMonitoring = false
    @Volatile private var isPausedFlag = false

    companion object {
        const val ACTION_START = "ACTION_START_RECORDING"
        const val ACTION_STOP = "ACTION_STOP_RECORDING"
        const val ACTION_PAUSE = "ACTION_PAUSE_RECORDING"
        const val ACTION_RESUME = "ACTION_RESUME_RECORDING"
        const val EXTRA_CATEGORY = "EXTRA_CATEGORY"
        const val EXTRA_GAIN = "EXTRA_GAIN"
        const val EXTRA_NOISE_GATE = "EXTRA_NOISE_GATE"
        const val CHANNEL_ID = "CallNoteRecordingChannel"
        const val NOTIFICATION_ID = 1001

        private val _isRecording = MutableStateFlow(false)
        val isRecordingFlow: StateFlow<Boolean> = _isRecording

        private val _isPaused = MutableStateFlow(false)
        val isPausedFlow: StateFlow<Boolean> = _isPaused

        private val _elapsedSeconds = MutableStateFlow(0L)
        val elapsedSecondsFlow: StateFlow<Long> = _elapsedSeconds

        private val _amplitude = MutableStateFlow(0f)
        val amplitudeFlow: StateFlow<Float> = _amplitude

        var isRecording: Boolean
            get() = _isRecording.value
            private set(value) { _isRecording.value = value }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val category = intent.getStringExtra(EXTRA_CATEGORY) ?: "StudioVoice"
                startForegroundRecording(category)
            }
            ACTION_PAUSE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    try {
                        mediaRecorder?.pause()
                        isPausedFlag = true
                        _isPaused.value = true
                    } catch (_: Exception) { }
                }
            }
            ACTION_RESUME -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    try {
                        mediaRecorder?.resume()
                        isPausedFlag = false
                        _isPaused.value = false
                    } catch (_: Exception) { }
                }
            }
            ACTION_STOP -> stopRecordingAndService()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundRecording(category: String) {
        if (isRecording) return

        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(category),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
        )

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val outputFile = File(FileUtils.getRecordingsDir(this), "${category}_HD_${timeStamp}.m4a")

        try {
            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                // Native MIC gives full, loud, natural studio clarity with NO robotic/whispering distortion
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                // Studio HD Bitrate & Sample Rate
                setAudioEncodingBitRate(256000)
                setAudioSamplingRate(48000)
                setOutputFile(outputFile.absolutePath)
                prepare()
                start()
            }

            isRecording = true
            isPausedFlag = false
            _isPaused.value = false
            _elapsedSeconds.value = 0L
            keepMonitoring = true

            // Real-time timer & sound level meter for UI
            monitorThread = thread(start = true) {
                var elapsedMs = 0L
                while (keepMonitoring) {
                    try {
                        Thread.sleep(100)
                        if (!isPausedFlag) {
                            elapsedMs += 100
                            _elapsedSeconds.value = elapsedMs / 1000
                            val maxAmp = mediaRecorder?.maxAmplitude ?: 0
                            _amplitude.value = (maxAmp / 32767f).coerceIn(0f, 1f)
                        } else {
                            _amplitude.value = 0f
                        }
                    } catch (_: Exception) {
                        break
                    }
                }
                _amplitude.value = 0f
            }
        } catch (e: Exception) {
            e.printStackTrace()
            stopRecordingAndService()
        }
    }

    private fun stopRecordingAndService() {
        keepMonitoring = false
        try {
            monitorThread?.interrupt()
            monitorThread = null
        } catch (_: Exception) { }

        if (isRecording) {
            try {
                mediaRecorder?.stop()
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                try { mediaRecorder?.release() } catch (_: Exception) { }
                mediaRecorder = null
                isRecording = false
                isPausedFlag = false
                _isPaused.value = false
                _amplitude.value = 0f
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "HD Studio Recording", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(category: String): Notification {
        val stopIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("HD Studio Recording • $category")
            .setContentText("256kbps AAC • 48kHz Crystal Clear Audio")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopRecordingAndService()
        super.onDestroy()
    }
}
