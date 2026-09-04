package com.example.laberampel

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/**
 * Drives [AudioCaptureService], a continuous foreground-service capture backbone (Phase 1, see
 * DEVELOPMENT_PLAN.md §4) that now also runs Phase 2's diarization pipeline. This Activity picks
 * the expected speaker count before starting a session, starts/stops it, and reflects its live
 * speech/silence state and per-speaker running durations — the actual capture, VAD, embedding,
 * and clustering all live in the service so they survive backgrounding.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var btnRecord: MaterialButton
    private lateinit var tvStatus: TextView
    private lateinit var tvSpeakerCount: TextView
    private lateinit var btnSpeakerCountMinus: MaterialButton
    private lateinit var btnSpeakerCountPlus: MaterialButton
    private lateinit var speakerListContainer: LinearLayout

    private var isSessionRunning = false
    private var isBound = false
    private var boundService: AudioCaptureService? = null
    private var speakerCount = AudioCaptureService.DEFAULT_MAX_SPEAKERS

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as AudioCaptureService.LocalBinder
            boundService = binder.getService()
            isBound = true
            isSessionRunning = true
            updateUiForRunningState()
            observeSpeechState()
            observeSpeakerDurations()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            isBound = false
        }
    }

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results[Manifest.permission.RECORD_AUDIO] == true) {
                startSession()
            } else {
                tvStatus.text = getString(R.string.status_stopped)
                // TODO(Phase 3 UI): surface denial to the user instead of only resetting status.
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        btnRecord = findViewById(R.id.btnRecord)
        tvStatus = findViewById(R.id.tvStatus)
        tvSpeakerCount = findViewById(R.id.tvSpeakerCount)
        btnSpeakerCountMinus = findViewById(R.id.btnSpeakerCountMinus)
        btnSpeakerCountPlus = findViewById(R.id.btnSpeakerCountPlus)
        speakerListContainer = findViewById(R.id.speakerListContainer)

        updateSpeakerCountLabel()

        btnRecord.setOnClickListener {
            if (isSessionRunning) {
                stopSession()
            } else {
                requestPermissionsThenStart()
            }
        }

        btnSpeakerCountMinus.setOnClickListener {
            if (speakerCount > MIN_SPEAKER_COUNT) {
                speakerCount--
                updateSpeakerCountLabel()
            }
        }
        btnSpeakerCountPlus.setOnClickListener {
            if (speakerCount < MAX_SPEAKER_COUNT) {
                speakerCount++
                updateSpeakerCountLabel()
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    override fun onStart() {
        super.onStart()
        // Flags = 0 (no BIND_AUTO_CREATE): binds to the service only if it's already running,
        // which lets the UI recover the right start/stop state after e.g. a rotation without
        // starting a session that wasn't already there.
        val bound = bindService(Intent(this, AudioCaptureService::class.java), connection, 0)
        if (!bound) {
            isSessionRunning = false
            updateUiForRunningState()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        // Deliberately not stopping the service here: a running session must survive the
        // Activity being backgrounded, per Phase 1's exit criteria.
    }

    private fun requestPermissionsThenStart() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startSession()
        } else {
            requestPermissions.launch(missing.toTypedArray())
        }
    }

    private fun startSession() {
        val intent = Intent(this, AudioCaptureService::class.java)
            .putExtra(AudioCaptureService.EXTRA_MAX_SPEAKERS, speakerCount)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun stopSession() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        boundService = null
        stopService(Intent(this, AudioCaptureService::class.java))
        isSessionRunning = false
        updateUiForRunningState()
    }

    private fun observeSpeechState() {
        val service = boundService ?: return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.isSpeechDetected.collect { speechDetected ->
                    tvStatus.text = getString(
                        if (speechDetected) R.string.status_listening_speech
                        else R.string.status_listening_silence,
                    )
                }
            }
        }
    }

    private fun observeSpeakerDurations() {
        val service = boundService ?: return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.speakerDurationsMs.collect { durations -> renderSpeakerDurations(durations) }
            }
        }
    }

    private fun renderSpeakerDurations(durationsMs: Map<Int, Long>) {
        speakerListContainer.removeAllViews()
        durationsMs.entries.sortedBy { it.key }.forEach { (slot, ms) ->
            val row = TextView(this).apply {
                text = getString(R.string.speaker_row_format, slot + 1, formatDuration(ms))
                textSize = 16f
            }
            speakerListContainer.addView(row)
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return "%d:%02d".format(minutes, seconds)
    }

    private fun updateSpeakerCountLabel() {
        tvSpeakerCount.text = speakerCount.toString()
    }

    private fun updateUiForRunningState() {
        btnRecord.text = getString(if (isSessionRunning) R.string.stop else R.string.record)
        btnSpeakerCountMinus.isEnabled = !isSessionRunning
        btnSpeakerCountPlus.isEnabled = !isSessionRunning
        if (!isSessionRunning) {
            tvStatus.text = getString(R.string.status_stopped)
            speakerListContainer.removeAllViews()
        }
    }

    companion object {
        private const val MIN_SPEAKER_COUNT = 1
        private const val MAX_SPEAKER_COUNT = 8
    }
}
