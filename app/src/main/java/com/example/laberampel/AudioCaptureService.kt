package com.example.laberampel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.log10

/**
 * Continuous, lifecycle-safe capture backbone (Phase 1 of DEVELOPMENT_PLAN.md §4).
 *
 * Runs as a foreground service so it survives backgrounding/screen-off, per Android's
 * requirement for any sustained microphone use. Audio is read into a small bounded
 * [AudioRingBuffer] — never a file — and gated through a placeholder energy-based speech/silence
 * detector (candidate A from §3.1: cheap, but explicitly *not* sufficient for real diarization).
 * Replacing this with an actual VAD algorithm (WebRTC/Silero, per §4 Phase 1) is a separate,
 * deliberate step — see the decision log for why it wasn't bundled into this pass.
 */
class AudioCaptureService : Service() {

    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        fun getService(): AudioCaptureService = this@AudioCaptureService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val _isSpeechDetected = MutableStateFlow(false)
    val isSpeechDetected: StateFlow<Boolean> = _isSpeechDetected.asStateFlow()

    private var captureJob: Job? = null
    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private var audioRecord: AudioRecord? = null
    private var ringBuffer: AudioRingBuffer? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            },
        )

        if (captureJob == null) {
            startCapture()
        }

        // Not restarted automatically by the system if killed — a listening session should
        // resume only from an explicit user tap, not silently reappear.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        stopCapture()
        serviceJob.cancel()
    }

    private fun startCapture() {
        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (bufferSize <= 0) {
            Log.e(TAG, "AudioRecord.getMinBufferSize failed ($bufferSize); not starting capture")
            stopSelf()
            return
        }

        // VOICE_RECOGNITION (falling back to MIC if unsupported) rather than plain MIC: it
        // typically disables AGC/noise suppression, which matters for consistent loudness
        // features and, later, embeddings — see STATUS.md "Notable issues".
        val record = createAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferSize)
            ?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            ?: createAudioRecord(MediaRecorder.AudioSource.MIC, bufferSize)

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "Failed to initialize AudioRecord on any source")
            stopSelf()
            return
        }
        audioRecord = record
        ringBuffer = AudioRingBuffer(SAMPLE_RATE_HZ * RING_BUFFER_SECONDS)

        record.startRecording()

        var consecutiveSpeechChunks = 0
        var consecutiveSilenceChunks = 0

        captureJob = serviceScope.launch {
            val audioData = ShortArray(bufferSize)
            try {
                while (isActive) {
                    val readSize = record.read(audioData, 0, audioData.size)
                    if (readSize > 0) {
                        ringBuffer?.write(audioData, readSize)
                        val loudnessDb = calculateLoudnessDb(audioData, readSize)
                        if (loudnessDb >= SPEECH_THRESHOLD_DB) {
                            consecutiveSpeechChunks++
                            consecutiveSilenceChunks = 0
                        } else {
                            consecutiveSilenceChunks++
                            consecutiveSpeechChunks = 0
                        }
                        if (consecutiveSpeechChunks >= HYSTERESIS_CHUNKS) {
                            _isSpeechDetected.value = true
                        } else if (consecutiveSilenceChunks >= HYSTERESIS_CHUNKS) {
                            _isSpeechDetected.value = false
                        }
                    }
                }
            } finally {
                record.stop()
                record.release()
            }
        }
    }

    private fun createAudioRecord(source: Int, bufferSize: Int): AudioRecord? = try {
        AudioRecord(
            source,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
    } catch (e: SecurityException) {
        Log.e(TAG, "RECORD_AUDIO permission missing when opening AudioRecord", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "AudioRecord source $source unavailable: ${e.message}")
        null
    }

    private fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        audioRecord = null
        ringBuffer = null
        _isSpeechDetected.value = false
    }

    private fun calculateLoudnessDb(samples: ShortArray, length: Int): Double {
        var sum = 0L
        for (i in 0 until length) {
            val s = samples[i].toLong()
            sum += s * s
        }
        return 10 * log10(sum.toDouble() / length)
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, AudioCaptureService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_stop_action), stopPendingIntent)
            .build()
    }

    companion object {
        private const val TAG = "AudioCaptureService"
        private const val CHANNEL_ID = "audio_capture"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.example.laberampel.action.STOP"

        private const val SAMPLE_RATE_HZ = 44100
        private const val RING_BUFFER_SECONDS = 2

        // Placeholder energy gate (candidate A, §3.1) — not real VAD, just enough to prove the
        // continuous-capture backbone and give live "is anyone talking" feedback in Phase 1.
        private const val SPEECH_THRESHOLD_DB = 45.0
        private const val HYSTERESIS_CHUNKS = 3
    }
}
