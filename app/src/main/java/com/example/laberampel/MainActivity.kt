package com.example.laberampel

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.widget.RadioGroup
import android.widget.SeekBar
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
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
import com.konovalov.vad.silero.config.Mode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Drives [AudioCaptureService], a continuous foreground-service capture backbone (Phase 1, see
 * DEVELOPMENT_PLAN.md §4) that now also runs Phase 2's diarization pipeline. This Activity picks
 * the expected speaker count before starting a session, starts/stops it, and reflects its live
 * speech/silence state and per-speaker running durations as proportional bars (Phase 3) — the
 * actual capture, VAD, embedding, and clustering all live in the service so they survive
 * backgrounding.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var btnRecord: MaterialButton
    private lateinit var tvStatus: TextView
    private lateinit var tvSpeakerCount: TextView
    private lateinit var btnSpeakerCountMinus: MaterialButton
    private lateinit var btnSpeakerCountPlus: MaterialButton
    private lateinit var btnSettings: MaterialButton
    private lateinit var tvListLabel: TextView
    private lateinit var speakerListContainer: LinearLayout
    private lateinit var settings: AppSettings

    private var isSessionRunning = false
    private var isBound = false
    private var boundService: AudioCaptureService? = null
    private var speakerCount = AudioCaptureService.DEFAULT_MAX_SPEAKERS

    // The last durations map seen while running -- frozen and displayed as the session summary
    // after stop, instead of being cleared away (Phase 3: "a simple end-of-session view").
    private var lastKnownDurations: Map<Int, Long> = emptyMap()

    // Explicitly canceled on stop so a late emission from the just-stopped service can't race
    // with (and overwrite) the frozen summary render.
    private var speechJob: Job? = null
    private var durationsJob: Job? = null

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
                // TODO(Phase 5 accessibility pass): surface denial to the user instead of only
                // resetting status.
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        settings = AppSettings(this)

        btnRecord = findViewById(R.id.btnRecord)
        tvStatus = findViewById(R.id.tvStatus)
        tvSpeakerCount = findViewById(R.id.tvSpeakerCount)
        btnSpeakerCountMinus = findViewById(R.id.btnSpeakerCountMinus)
        btnSpeakerCountPlus = findViewById(R.id.btnSpeakerCountPlus)
        btnSettings = findViewById(R.id.btnSettings)
        tvListLabel = findViewById(R.id.tvListLabel)
        speakerListContainer = findViewById(R.id.speakerListContainer)

        updateSpeakerCountLabel()
        updateUiForRunningState()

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
        btnSettings.setOnClickListener { showSettingsDialog() }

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
        clearForNewSession()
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
            .putExtra(AudioCaptureService.EXTRA_VAD_MODE, settings.vadMode.name)
            .putExtra(AudioCaptureService.EXTRA_CLUSTERING_THRESHOLD, settings.clusteringThreshold)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun stopSession() {
        speechJob?.cancel()
        durationsJob?.cancel()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        boundService = null
        stopService(Intent(this, AudioCaptureService::class.java))
        isSessionRunning = false
        updateUiForRunningState()
        showSessionSummary()
    }

    private fun observeSpeechState() {
        val service = boundService ?: return
        speechJob = lifecycleScope.launch {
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
        durationsJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.speakerDurationsMs.collect { durations ->
                    lastKnownDurations = durations
                    tvListLabel.visibility = View.GONE
                    renderInto(durations)
                }
            }
        }
    }

    /** Freezes the last live durations as a "Session summary" instead of clearing them away. */
    private fun showSessionSummary() {
        tvListLabel.text = getString(R.string.speaker_summary_label)
        tvListLabel.visibility = if (lastKnownDurations.isEmpty()) View.GONE else View.VISIBLE
        renderInto(lastKnownDurations)
    }

    private fun clearForNewSession() {
        lastKnownDurations = emptyMap()
        tvListLabel.visibility = View.GONE
        speakerListContainer.removeAllViews()
    }

    /** Renders [durationsMs] as proportional per-speaker bars, or the empty-state placeholder. */
    private fun renderInto(durationsMs: Map<Int, Long>) {
        speakerListContainer.removeAllViews()
        if (durationsMs.isEmpty()) {
            speakerListContainer.addView(placeholderTextView(R.string.speaker_empty_state))
            return
        }
        val total = durationsMs.values.sum().coerceAtLeast(1L)
        durationsMs.entries.sortedByDescending { it.value }.forEach { (slot, ms) ->
            val fraction = ms.toFloat() / total.toFloat()
            speakerListContainer.addView(buildSpeakerRow(slot, ms, fraction))
        }
        // The clusterer folds overflow into the nearest existing slot rather than crashing or
        // silently misattributing (DEVELOPMENT_PLAN.md §2) -- surface that it's happening once
        // the found-speaker count reaches what the user was asked for, so a plateau in the list
        // doesn't read as a bug.
        if (durationsMs.size >= speakerCount) {
            speakerListContainer.addView(
                placeholderTextView(R.string.speaker_cap_reached_hint, subtle = true),
            )
        }
    }

    private fun buildSpeakerRow(slot: Int, ms: Long, fraction: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(16) }
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val nameView = TextView(this).apply {
            text = getString(R.string.speaker_row_format, slot + 1)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val detailView = TextView(this).apply {
            text = getString(
                R.string.speaker_row_detail_format,
                formatDuration(ms),
                (fraction * 100).roundToInt(),
            )
            textSize = 13f
            alpha = 0.75f
        }
        header.addView(nameView)
        header.addView(detailView)

        val barRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(12),
            ).apply { topMargin = dp(6) }
        }
        val fillWeight = fraction.coerceIn(0f, 1f)
        barRow.addView(barSegment(speakerColor(slot), fillWeight))
        barRow.addView(barSegment(ContextCompat.getColor(this, R.color.bar_track), 1f - fillWeight))

        row.addView(header)
        row.addView(barRow)
        return row
    }

    private fun barSegment(color: Int, weight: Float): View = View(this).apply {
        setBackgroundResource(R.drawable.bg_bar_segment)
        backgroundTintList = ColorStateList.valueOf(color)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
    }

    private fun placeholderTextView(@StringRes resId: Int, subtle: Boolean = false): TextView =
        TextView(this).apply {
            text = getString(resId)
            textSize = if (subtle) 12f else 15f
            alpha = if (subtle) 0.6f else 0.8f
            if (subtle) setPadding(0, dp(8), 0, 0)
        }

    private fun speakerColor(slot: Int): Int =
        ContextCompat.getColor(this, SPEAKER_COLORS[slot % SPEAKER_COLORS.size])

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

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
        val label = getString(if (isSessionRunning) R.string.stop else R.string.record)
        btnRecord.text = label
        // TalkBack reads contentDescription over visible text when both are set -- without this,
        // a screen reader would always announce "record" even while the button reads "Stop".
        btnRecord.contentDescription = label
        btnSpeakerCountMinus.isEnabled = !isSessionRunning
        btnSpeakerCountPlus.isEnabled = !isSessionRunning
        // Settings (VAD sensitivity, clustering threshold) only take effect at session start --
        // disabled while running so it's clear a mid-session change wouldn't do anything yet.
        btnSettings.isEnabled = !isSessionRunning
        if (!isSessionRunning) {
            tvStatus.text = getString(R.string.status_stopped)
        }
    }

    private fun showSettingsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_settings, null)
        val rgVadMode = dialogView.findViewById<RadioGroup>(R.id.rgVadMode)
        val tvThresholdValue = dialogView.findViewById<TextView>(R.id.tvThresholdValue)
        val sbThreshold = dialogView.findViewById<SeekBar>(R.id.sbThreshold)

        fun modeToRadioId(mode: Mode) = when (mode) {
            Mode.AGGRESSIVE -> R.id.rbVadAggressive
            Mode.VERY_AGGRESSIVE -> R.id.rbVadVeryAggressive
            else -> R.id.rbVadNormal
        }

        fun radioIdToMode(id: Int) = when (id) {
            R.id.rbVadAggressive -> Mode.AGGRESSIVE
            R.id.rbVadVeryAggressive -> Mode.VERY_AGGRESSIVE
            else -> Mode.NORMAL
        }

        fun renderThreshold(progress: Int) {
            tvThresholdValue.text = "%.2f".format(progress / 100f)
        }

        rgVadMode.check(modeToRadioId(settings.vadMode))
        val initialProgress = (settings.clusteringThreshold * 100).roundToInt()
        sbThreshold.progress = initialProgress
        renderThreshold(initialProgress)
        sbThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) =
                renderThreshold(progress)
            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })

        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(dialogView)
            .setPositiveButton(R.string.settings_save) { _, _ ->
                settings.vadMode = radioIdToMode(rgVadMode.checkedRadioButtonId)
                settings.clusteringThreshold = sbThreshold.progress / 100f
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .setNeutralButton(R.string.settings_reset) { _, _ -> settings.resetToDefaults() }
            .show()
    }

    companion object {
        private const val MIN_SPEAKER_COUNT = 1
        private const val MAX_SPEAKER_COUNT = 8

        private val SPEAKER_COLORS = intArrayOf(
            R.color.speaker_1,
            R.color.speaker_2,
            R.color.speaker_3,
            R.color.speaker_4,
            R.color.speaker_5,
            R.color.speaker_6,
            R.color.speaker_7,
            R.color.speaker_8,
        )
    }
}
