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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/**
 * Phase 1 (see DEVELOPMENT_PLAN.md §4): drives [AudioCaptureService], a continuous foreground-
 * service capture backbone, instead of the old one-shot 5-second recorder. This Activity only
 * starts/stops the session and reflects its live speech/silence state — the actual capture and
 * placeholder VAD gate live in the service so they survive backgrounding.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var btnRecord: MaterialButton
    private lateinit var tvStatus: android.widget.TextView

    private var isSessionRunning = false
    private var isBound = false
    private var boundService: AudioCaptureService? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as AudioCaptureService.LocalBinder
            boundService = binder.getService()
            isBound = true
            isSessionRunning = true
            updateUiForRunningState()
            observeSpeechState()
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

        btnRecord.setOnClickListener {
            if (isSessionRunning) {
                stopSession()
            } else {
                requestPermissionsThenStart()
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

    private fun updateUiForRunningState() {
        btnRecord.text = getString(if (isSessionRunning) R.string.stop else R.string.record)
        if (!isSessionRunning) {
            tvStatus.text = getString(R.string.status_stopped)
        }
    }
}
