package com.example.laberampel

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Log
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import kotlin.math.log10

/**
 * Phase 0 state: this Activity still just runs a fixed-duration loudness probe, same as
 * before. What changed here (see DEVELOPMENT_PLAN.md, Phase 0) is fixing two lifecycle bugs:
 * the permission flow had no result handling at all, and the recording thread had no way to
 * be stopped if the Activity was destroyed while it was running. Both the one-shot 5-second
 * duration and the raw background Thread are intentionally still here — Phase 1 replaces this
 * whole approach with a foreground Service driving continuous capture.
 */
class MainActivity : AppCompatActivity() {

    // Fires once the user answers the system RECORD_AUDIO permission dialog. This replaces
    // ActivityCompat.requestPermissions() + overriding onRequestPermissionsResult() and
    // matching a request code by hand -- the old code called requestPermissions() but never
    // implemented the callback, so a first-time "Allow" tap did nothing until the button was
    // tapped again with permission already granted.
    private val requestRecordAudioPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startRecording()
            } else {
                Log.w(TAG, "RECORD_AUDIO permission denied by user")
                // TODO(Phase 3 UI): surface this to the user instead of only logging it.
            }
        }

    // Guards against a second tap starting a second AudioRecord/Thread while one is already
    // running, and lets onDestroy() ask the recording thread to stop instead of leaking it.
    @Volatile
    private var isRecording = false
    private var recordingThread: Thread? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        val btnRecord = findViewById<MaterialButton>(R.id.btnRecord)
        btnRecord.setOnClickListener {
            if (isRecording) return@setOnClickListener
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                startRecording()
            } else {
                requestRecordAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        // below is something I don't get yet
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Ask the recording thread to stop rather than leaking it past Activity destruction.
        isRecording = false
        recordingThread?.interrupt()
    }

    companion object {
        private const val TAG = "AudioRecording"
        const val RECORDER_SAMPLERATE = 44100 // Example value, CD quality
        const val RECORDER_CHANNELS = AudioFormat.CHANNEL_IN_MONO // Example value
        const val RECORDER_AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT // Example value
    }

    private fun startRecording() {
        val bufferSize = AudioRecord.getMinBufferSize(RECORDER_SAMPLERATE, RECORDER_CHANNELS, RECORDER_AUDIO_ENCODING)
        val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, RECORDER_SAMPLERATE, RECORDER_CHANNELS, RECORDER_AUDIO_ENCODING, bufferSize)
        val audioData = ShortArray(bufferSize)
        isRecording = true
        recorder.startRecording()

        recordingThread = Thread {
            try {
                val endTime = System.currentTimeMillis() + 5000 // Record for 5 seconds
                while (isRecording && System.currentTimeMillis() < endTime && !Thread.currentThread().isInterrupted) {
                    val readSize = recorder.read(audioData, 0, audioData.size)
                    if (readSize > 0) {
                        val loudness = calculateLoudness(audioData.copyOfRange(0, readSize))
                        Log.v(TAG, "Current loudness: $loudness dB")
                    }
                }
            } finally {
                recorder.stop()
                recorder.release()
                isRecording = false
            }
        }.also { it.start() }
    }

    private fun calculateLoudness(audioSamples: ShortArray): Double {
        var sum: Long = 0
        audioSamples.forEach { sample ->
            sum += sample * sample
        }
        return 10 * log10(sum.toDouble() / audioSamples.size)
    }
}
