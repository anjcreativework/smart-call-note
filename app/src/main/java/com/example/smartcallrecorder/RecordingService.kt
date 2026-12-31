package com.example.smartcallrecorder

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class RecordingService : Service() {

    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    @Volatile
    private var keepRecording = false

    companion object {
        const val ACTION_START = "ACTION_START_RECORDING"
        const val ACTION_STOP = "ACTION_STOP_RECORDING"
        const val EXTRA_CATEGORY = "EXTRA_CATEGORY"
        const val CHANNEL_ID = "CallNoteRecordingChannel"
        const val NOTIFICATION_ID = 1001

        private const val SAMPLE_RATE = 48000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val CLEAN_GAIN = 1.4f
        private const val NOISE_GATE_THRESHOLD = 320.0
        private const val HIGH_PASS_HZ = 90.0

        @Volatile
        var isRecording: Boolean = false
            private set
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val category = intent.getStringExtra(EXTRA_CATEGORY) ?: "StudioVoice"
                startForegroundRecording(category)
            }
            ACTION_STOP -> stopRecordingAndService()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startForegroundRecording(category: String) {
        if (isRecording || keepRecording) return

        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(category),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
        )

        try {
            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            if (minBufferSize <= 0) {
                throw IllegalStateException("This device does not support 48kHz mono PCM recording (AudioRecord error $minBufferSize).")
            }

            val bufferSize = max(minBufferSize * 2, 8192)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                throw IllegalStateException("AudioRecord could not initialize at 48kHz on this device.")
            }
            audioRecord = recorder

            val sessionId = recorder.audioSessionId
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val recordingsDir = FileUtils.getRecordingsDir(this)
            if (!recordingsDir.exists() && !recordingsDir.mkdirs()) {
                throw IllegalStateException("Could not create recordings directory.")
            }
            val safeCategory = category.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val outputFile = File(recordingsDir, "${safeCategory}_HD_${timestamp}.wav")

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Microphone did not enter recording state.")
            }

            keepRecording = true
            isRecording = true
            recordingThread = thread(name = "StudioVoiceRecorder", start = true) {
                try {
                    writeCleanStudioWav(outputFile, bufferSize)
                } catch (e: Exception) {
                    e.printStackTrace()
                } finally {
                    isRecording = false
                    keepRecording = false
                    stopSelf()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            stopRecordingAndService()
        }
    }

    private fun writeCleanStudioWav(outputFile: File, bufferSize: Int) {
        val pcmBuffer = ShortArray(bufferSize / 2)
        val byteBuffer = ByteArray(bufferSize)
        var totalAudioLen = 0L

        // One-pole high-pass filter: approximately 90Hz at 48kHz.
        val hpAlpha = (1.0 - exp(-2.0 * Math.PI * HIGH_PASS_HZ / SAMPLE_RATE)).toFloat()
        var previousInput = 0.0f
        var previousOutput = 0.0f

        // Block RMS gate with smoothed attack/release to reduce pumping and clicks.
        var gateGain = 0.0f

        FileOutputStream(outputFile).use { fos ->
            fos.write(ByteArray(44))
            while (keepRecording) {
                val recorder = audioRecord ?: break
                val readCount = recorder.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
                if (readCount < 0) {
                    if (keepRecording) throw IllegalStateException("AudioRecord read failed: $readCount")
                    break
                }
                if (readCount == 0) continue

                val filteredSamples = FloatArray(readCount)
                var sumSquares = 0.0
                for (i in 0 until readCount) {
                    val input = pcmBuffer[i].toFloat()
                    val output = previousOutput + hpAlpha * (input - previousInput)
                    previousInput = input
                    previousOutput = output
                    filteredSamples[i] = output
                    sumSquares += output.toDouble() * output.toDouble()
                }

                val rms = sqrt(sumSquares / readCount)
                val targetGate = if (rms >= NOISE_GATE_THRESHOLD) 1.0f else 0.0f
                val attack = 0.35f
                val release = 0.08f
                val smoothing = if (targetGate > gateGain) attack else release
                gateGain += (targetGate - gateGain) * smoothing

                val bb = ByteBuffer.wrap(byteBuffer, 0, readCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until readCount) {
                    val processed = (filteredSamples[i] * gateGain * CLEAN_GAIN).toInt()
                    val clamped = max(Short.MIN_VALUE.toInt(), min(Short.MAX_VALUE.toInt(), processed))
                    bb.putShort(clamped.toShort())
                }
                fos.write(byteBuffer, 0, readCount * 2)
                totalAudioLen += readCount * 2L
            }
        }
        updateWavHeader(outputFile, totalAudioLen)
    }

    private fun updateWavHeader(file: File, audioLength: Long) {
        val dataLength = audioLength.coerceAtMost(0xFFFFFFFFL - 36L)
        val riffLength = dataLength + 36L
        val byteRate = SAMPLE_RATE * 2L
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(riffLength.toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(SAMPLE_RATE)
        header.putInt(byteRate.toInt())
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataLength.toInt())

        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(header.array())
        }
    }

    private fun stopRecordingAndService() {
        keepRecording = false
        // Stop first to unblock a blocking AudioRecord.read(), then wait for WAV finalization.
        try {
            audioRecord?.let { recorder ->
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            if (Thread.currentThread() !== recordingThread) recordingThread?.join(3000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            recordingThread = null
            try { noiseSuppressor?.release() } catch (_: Exception) { }
            noiseSuppressor = null
            try { agc?.release() } catch (_: Exception) { }
            agc = null
            try { audioRecord?.release() } catch (_: Exception) { }
            audioRecord = null
            isRecording = false
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HD Studio Voice Recording",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(category: String): Notification {
        val stopIntent = Intent(this, RecordingService::class.java).apply { action = ACTION_STOP }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("HD Studio Recording ($category)")
            .setContentText("48kHz • High-pass filter & noise gate active")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopRecordingAndService()
        super.onDestroy()
    }
}
