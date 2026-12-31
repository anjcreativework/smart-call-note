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
import kotlin.math.max
import kotlin.math.min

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
        private const val SAMPLE_RATE = 44100
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        // Loudspeaker eken ena voice eka boost karanna (2.5x volume boost)
        private const val VOICE_GAIN_BOOST = 2.5f

        var isRecording: Boolean = false
            private set
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val category = intent.getStringExtra(EXTRA_CATEGORY) ?: "General"
                startForegroundRecording(category)
            }
            ACTION_STOP -> stopRecordingAndService()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startForegroundRecording(category: String) {
        if (isRecording) return

        createNotificationChannel()
        val notification = buildNotification(category)

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
        )

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = max(minBufferSize * 2, 4096)

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val outputFile = File(FileUtils.getRecordingsDir(this), "${category}_${timeStamp}.wav")

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            val sessionId = audioRecord!!.audioSessionId

            // Hardware Noise Suppression ON
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply {
                    enabled = true
                }
            }

            // Hardware Automatic Gain Control ON
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply {
                    enabled = true
                }
            }

            audioRecord?.startRecording()
            keepRecording = true
            isRecording = true

            recordingThread = thread(start = true) {
                writeWavFile(outputFile, bufferSize)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            stopRecordingAndService()
        }
    }

    private fun writeWavFile(outputFile: File, bufferSize: Int) {
        val pcmBuffer = ShortArray(bufferSize / 2)
        val byteBuffer = ByteArray(bufferSize)
        var totalAudioLen = 0L

        FileOutputStream(outputFile).use { fos ->
            // Placeholder 44-byte WAV header
            fos.write(ByteArray(44))

            while (keepRecording) {
                val readCount = audioRecord?.read(pcmBuffer, 0, pcmBuffer.size) ?: 0
                if (readCount > 0) {
                    val bb = ByteBuffer.wrap(byteBuffer, 0, readCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until readCount) {
                        // Software voice boost + clipping protection
                        val boosted = (pcmBuffer[i] * VOICE_GAIN_BOOST).toInt()
                        val clamped = max(Short.MIN_VALUE.toInt(), min(Short.MAX_VALUE.toInt(), boosted)).toShort()
                        bb.putShort(clamped)
                    }
                    fos.write(byteBuffer, 0, readCount * 2)
                    totalAudioLen += readCount * 2
                }
            }
        }

        // Update WAV header with final file size
        updateWavHeader(outputFile, totalAudioLen)
    }

    private fun updateWavHeader(file: File, totalAudioLen: Long) {
        val totalDataLen = totalAudioLen + 36
        val byteRate = (SAMPLE_RATE * 1 * 16 / 8).toLong()

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte()
        header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        header[16] = 16
        header[17] = 0
        header[18] = 0
        header[19] = 0
        header[20] = 1 // PCM format
        header[21] = 0
        header[22] = 1 // Mono
        header[23] = 0
        header[24] = (SAMPLE_RATE and 0xff).toByte()
        header[25] = ((SAMPLE_RATE shr 8) and 0xff).toByte()
        header[26] = ((SAMPLE_RATE shr 16) and 0xff).toByte()
        header[27] = ((SAMPLE_RATE shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = 2
        header[33] = 0
        header[34] = 16
        header[35] = 0
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        header[40] = (totalAudioLen and 0xff).toByte()
        header[41] = ((totalAudioLen shr 8) and 0xff).toByte()
        header[42] = ((totalAudioLen shr 16) and 0xff).toByte()
        header[43] = ((totalAudioLen shr 24) and 0xff).toByte()

        try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(header)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun stopRecordingAndService() {
        keepRecording = false
        try {
            recordingThread?.join(1000)
            audioRecord?.stop()
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            noiseSuppressor?.release()
            noiseSuppressor = null
            agc?.release()
            agc = null
            audioRecord?.release()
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
                "Active Call & Voice Recording",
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
            .setContentTitle("Recording ($category) • Enhanced")
            .setContentText("Noise reduction & voice boost active. Use loudspeaker.")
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
