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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class RecordingService : Service() {

    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    @Volatile private var keepRecording = false
    @Volatile private var isPausedFlag = false
    @Volatile private var currentGain = 1.5f
    @Volatile private var noiseGateEnabled = true
    @Volatile private var activeSampleRate = 44100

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

        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private val SAMPLE_RATES = intArrayOf(48000, 44100, 16000)
        private const val GATE_THRESHOLD_RMS = 115.0
        private const val GATE_FLOOR = 0.20f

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
                currentGain = intent.getFloatExtra(EXTRA_GAIN, 1.5f).coerceIn(1.0f, 3.0f)
                noiseGateEnabled = intent.getBooleanExtra(EXTRA_NOISE_GATE, true)
                startForegroundRecording(category)
            }
            ACTION_PAUSE -> if (isRecording) {
                isPausedFlag = true
                _isPaused.value = true
                _amplitude.value = 0f
            }
            ACTION_RESUME -> if (isRecording) {
                isPausedFlag = false
                _isPaused.value = false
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
            val recorderAndBuffer = createCompatibleRecorder()
                ?: throw IllegalStateException("Microphone initialization failed at 48kHz, 44.1kHz and 16kHz.")
            val recorder = recorderAndBuffer.first
            val bufferSize = recorderAndBuffer.second
            audioRecord = recorder
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(category))

            val sessionId = recorder.audioSessionId
            try {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                }
            } catch (_: Exception) { noiseSuppressor = null }
            try {
                if (AutomaticGainControl.isAvailable()) {
                    agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                }
            } catch (_: Exception) { agc = null }

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val directory = FileUtils.getRecordingsDir(this)
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("Could not create recordings directory.")
            }
            val safeCategory = category.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val outputFile = File(directory, "${safeCategory}_HD_${timestamp}.wav")

            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("Microphone did not start recording.")
            }

            keepRecording = true
            isPausedFlag = false
            isRecording = true
            _isPaused.value = false
            _elapsedSeconds.value = 0L
            _amplitude.value = 0f

            recordingThread = thread(name = "SmartCallNoteAudio", start = true) {
                try {
                    writeWavLoop(outputFile, bufferSize, activeSampleRate)
                } catch (e: Exception) {
                    android.util.Log.e("RecordingService", "Recording loop failed", e)
                } finally {
                    keepRecording = false
                    isRecording = false
                    isPausedFlag = false
                    _isPaused.value = false
                    _amplitude.value = 0f
                    stopSelf()
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("RecordingService", "Could not start recording", e)
            stopRecordingAndService()
        }
    }

    @SuppressLint("MissingPermission")
    private fun createCompatibleRecorder(): Pair<AudioRecord, Int>? {
        for (rate in SAMPLE_RATES) {
            val minBuffer = try {
                AudioRecord.getMinBufferSize(rate, CHANNEL_CONFIG, AUDIO_FORMAT)
            } catch (_: Exception) { continue }
            if (minBuffer <= 0) continue

            val bufferSize = max(minBuffer * 2, 8192)
            val sources = intArrayOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
            for (source in sources) {
                val candidate = try {
                    AudioRecord(source, rate, CHANNEL_CONFIG, AUDIO_FORMAT, bufferSize)
                } catch (_: Exception) { null } ?: continue

                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    activeSampleRate = rate
                    return candidate to bufferSize
                }
                try { candidate.release() } catch (_: Exception) { }
            }
        }
        return null
    }

    private fun writeWavLoop(outputFile: File, bufferSize: Int, sampleRate: Int) {
        val pcmBuffer = ShortArray(bufferSize / 2)
        val byteBuffer = ByteArray(bufferSize)
        var totalBytesWritten = 0L
        var samplesWritten = 0L
        var previousInput = 0.0f
        var previousOutput = 0.0f
        val hpAlpha = (1.0 - kotlin.math.exp(-2.0 * Math.PI * 90.0 / sampleRate)).toFloat()
        var gateGain = 1.0f

        FileOutputStream(outputFile).use { output ->
            output.write(ByteArray(44))
            while (keepRecording) {
                val recorder = audioRecord ?: break
                val count = recorder.read(pcmBuffer, 0, pcmBuffer.size, AudioRecord.READ_BLOCKING)
                if (count < 0) {
                    if (keepRecording) throw IllegalStateException("AudioRecord read error: $count")
                    break
                }
                if (count == 0) continue
                if (isPausedFlag) {
                    _amplitude.value = 0f
                    continue
                }

                val filtered = FloatArray(count)
                var sumSquares = 0.0
                var peak = 0.0f
                for (i in 0 until count) {
                    val input = pcmBuffer[i].toFloat()
                    val outputSample = previousOutput + hpAlpha * (input - previousInput)
                    previousInput = input
                    previousOutput = outputSample
                    filtered[i] = outputSample
                    sumSquares += outputSample.toDouble() * outputSample.toDouble()
                    peak = max(peak, abs(outputSample))
                }

                val rms = sqrt(sumSquares / count)
                val targetGate = if (!noiseGateEnabled || rms >= GATE_THRESHOLD_RMS) 1.0f else GATE_FLOOR
                val smoothing = if (targetGate > gateGain) 0.25f else 0.035f
                gateGain += (targetGate - gateGain) * smoothing

                val bytes = ByteBuffer.wrap(byteBuffer, 0, count * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until count) {
                    val sample = (filtered[i] * gateGain * currentGain).toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    bytes.putShort(sample.toShort())
                }
                output.write(byteBuffer, 0, count * 2)
                totalBytesWritten += count * 2L
                samplesWritten += count

                _amplitude.value = (peak / 18000f).coerceIn(0f, 1f)
                _elapsedSeconds.value = samplesWritten / sampleRate
            }
        }
        updateWavHeader(outputFile, totalBytesWritten, sampleRate)
    }

    private fun updateWavHeader(file: File, audioLength: Long, sampleRate: Int) {
        val dataLength = audioLength.coerceAtMost(0xFFFFFFFFL - 36L)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt((dataLength + 36L).toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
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
        isPausedFlag = false
        try {
            audioRecord?.let { recorder ->
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            }
        } catch (e: Exception) {
            android.util.Log.w("RecordingService", "Stopping AudioRecord", e)
        }

        val worker = recordingThread
        if (worker != null && Thread.currentThread() !== worker) {
            try { worker.join(5000) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        // Do not release the recorder while its writer thread is still finalizing the WAV file.
        if (worker == null || !worker.isAlive || Thread.currentThread() === worker) {
            recordingThread = null
            try { noiseSuppressor?.release() } catch (_: Exception) { }
            noiseSuppressor = null
            try { agc?.release() } catch (_: Exception) { }
            agc = null
            try { audioRecord?.release() } catch (_: Exception) { }
            audioRecord = null
        }

        isRecording = false
        _isPaused.value = false
        _amplitude.value = 0f
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HD Studio Recording",
                NotificationManager.IMPORTANCE_LOW
            )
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
            .setContentTitle("Recording • $category")
            .setContentText("Microphone active • ${activeSampleRate / 1000}kHz")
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
