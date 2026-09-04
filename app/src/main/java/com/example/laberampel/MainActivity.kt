package com.example.laberampel

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.konovalov.vad.silero.config.Mode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * Drives [AudioCaptureService], a continuous foreground-service capture backbone (Phase 1, see
 * DEVELOPMENT_PLAN.md §4) that now also runs Phase 2's diarization pipeline. This Activity picks
 * the expected speaker count before starting a session, starts/stops it, and reflects its live
 * speech/silence state and per-speaker running durations as proportional bars (Phase 3) — the
 * actual capture, VAD, embedding, and clustering all live in the service so they survive
 * backgrounding.
 *
 * UI is built from idiomatic Material 3 components (Phase 5 redesign, DEVELOPMENT_PLAN.md §10):
 * a [MaterialToolbar] top app bar (settings lives there as a menu action instead of a floating
 * button that used to overlap other content), an [ExtendedFloatingActionButton] for the primary
 * record/stop action, and [MaterialCardView] + [LinearProgressIndicator] per speaker row instead
 * of hand-built [View]s.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var btnRecord: ExtendedFloatingActionButton
    private lateinit var tvStatus: TextView
    private lateinit var tvSpeakerCount: TextView
    private lateinit var btnSpeakerCountMinus: MaterialButton
    private lateinit var btnSpeakerCountPlus: MaterialButton
    private lateinit var tvListLabel: TextView
    private lateinit var speakerListContainer: LinearLayout
    private lateinit var settings: AppSettings

    private var settingsMenuItem: MenuItem? = null

    private var isSessionRunning = false
    private var isBound = false
    private var boundService: AudioCaptureService? = null
    private var speakerCount = AudioCaptureService.DEFAULT_MAX_SPEAKERS

    // The last durations map seen while running -- frozen and displayed as the session summary
    // after stop, instead of being cleared away (Phase 3: "a simple end-of-session view").
    private var lastKnownDurations: Map<Int, Long> = emptyMap()

    // User-assigned speaker names (DEVELOPMENT_PLAN.md §11.1) -- in-memory only, scoped to this
    // Activity/app-process lifetime, NOT to a single recording session: survives a Stop -> Start
    // cycle deliberately (owner feedback 2026-09-04: clearing names on every restart was
    // surprising and meant retyping them), and is lost only when the app itself is closed, same
    // as anything else kept purely in memory. This is a heuristic, not a guaranteed identity
    // match: OnlineClusterer cold-starts its centroids every session, so "slot 0" in a new
    // session is whichever voice happens to speak first, not necessarily the same person who was
    // slot 0 last time -- a name can end up attached to the wrong person if the speaking order
    // changes between restarts. True cross-session re-identification would need persisted
    // embeddings, which is the much bigger, deliberately-deferred §11.2 decision, not this.
    private val speakerNames = mutableMapOf<Int, String>()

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

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))

        btnRecord = findViewById(R.id.btnRecord)
        tvStatus = findViewById(R.id.tvStatus)
        tvSpeakerCount = findViewById(R.id.tvSpeakerCount)
        btnSpeakerCountMinus = findViewById(R.id.btnSpeakerCountMinus)
        btnSpeakerCountPlus = findViewById(R.id.btnSpeakerCountPlus)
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

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        settingsMenuItem = menu.findItem(R.id.action_settings).apply { isEnabled = !isSessionRunning }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_settings) {
            showSettingsDialog()
            return true
        }
        return super.onOptionsItemSelected(item)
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
        // speakerNames deliberately NOT cleared here -- see its own doc comment: names persist
        // across a Stop -> Start cycle, only the durations reset for the new recording.
        tvListLabel.visibility = View.GONE
        speakerListContainer.removeAllViews()
    }

    private fun displayNameFor(slot: Int): String =
        speakerNames[slot] ?: getString(R.string.speaker_row_format, slot + 1)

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
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = MaterialColors.getColor(this, MaterialR.attr.colorOutlineVariant)
            isClickable = true
            isFocusable = true
            setOnClickListener { showRenameSpeakerDialog(slot) }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(14))
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val nameView = TextView(this).apply {
            text = displayNameFor(slot)
            setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleMedium)
        }
        val editIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_edit_24)
            contentDescription = getString(R.string.speaker_rename_content_description, displayNameFor(slot))
            imageTintList = ColorStateList.valueOf(
                MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant),
            )
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(6) }
        }
        nameRow.addView(nameView)
        nameRow.addView(editIcon)
        val detailView = TextView(this).apply {
            text = getString(
                R.string.speaker_row_detail_format,
                formatDuration(ms),
                (fraction * 100).roundToInt(),
            )
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodyMedium)
            setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
        }
        header.addView(nameRow)
        header.addView(detailView)

        val progress = LinearProgressIndicator(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            isIndeterminate = false
            max = PROGRESS_MAX
            progress = (fraction.coerceIn(0f, 1f) * PROGRESS_MAX).roundToInt()
            trackCornerRadius = dp(4)
            setIndicatorColor(speakerColor(slot))
            trackColor = MaterialColors.getColor(this, MaterialR.attr.colorSurfaceVariant)
        }

        content.addView(header)
        content.addView(progress)
        card.addView(content)
        return card
    }

    private fun placeholderTextView(@StringRes resId: Int, subtle: Boolean = false): TextView =
        TextView(this).apply {
            text = getString(resId)
            setTextAppearance(
                if (subtle) MaterialR.style.TextAppearance_Material3_BodySmall
                else MaterialR.style.TextAppearance_Material3_BodyMedium,
            )
            setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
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
        btnRecord.setIconResource(if (isSessionRunning) R.drawable.ic_stop_24 else R.drawable.ic_mic_24)
        btnSpeakerCountMinus.isEnabled = !isSessionRunning
        btnSpeakerCountPlus.isEnabled = !isSessionRunning
        // Settings (VAD sensitivity, clustering threshold) only take effect at session start --
        // disabled while running so it's clear a mid-session change wouldn't do anything yet.
        settingsMenuItem?.isEnabled = !isSessionRunning
        if (!isSessionRunning) {
            tvStatus.text = getString(R.string.status_stopped)
        }
    }

    private fun showSettingsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_settings, null)
        val rgVadMode = dialogView.findViewById<RadioGroup>(R.id.rgVadMode)
        val tvThresholdValue = dialogView.findViewById<TextView>(R.id.tvThresholdValue)
        val sliderThreshold = dialogView.findViewById<Slider>(R.id.sliderThreshold)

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

        fun renderThreshold(value: Int) {
            tvThresholdValue.text = "%.2f".format(value / 100f)
        }

        rgVadMode.check(modeToRadioId(settings.vadMode))
        val initialValue = (settings.clusteringThreshold * 100).roundToInt()
        sliderThreshold.value = initialValue.toFloat()
        renderThreshold(initialValue)
        sliderThreshold.addOnChangeListener { _, value, _ -> renderThreshold(value.roundToInt()) }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings)
            .setView(dialogView)
            .setPositiveButton(R.string.settings_save) { _, _ ->
                settings.vadMode = radioIdToMode(rgVadMode.checkedRadioButtonId)
                settings.clusteringThreshold = sliderThreshold.value / 100f
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .setNeutralButton(R.string.settings_reset) { _, _ -> settings.resetToDefaults() }
            .show()
    }

    /** Tap-to-rename a speaker card (DEVELOPMENT_PLAN.md §11.1) -- in-memory for this session only. */
    private fun showRenameSpeakerDialog(slot: Int) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_rename_speaker, null)
        val etName = dialogView.findViewById<TextInputEditText>(R.id.etSpeakerName)
        etName.setText(speakerNames[slot])
        etName.setSelection(etName.text?.length ?: 0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.speaker_rename_title)
            .setView(dialogView)
            .setPositiveButton(R.string.settings_save) { _, _ ->
                val name = etName.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) speakerNames.remove(slot) else speakerNames[slot] = name
                renderInto(lastKnownDurations)
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .setNeutralButton(R.string.speaker_rename_clear) { _, _ ->
                speakerNames.remove(slot)
                renderInto(lastKnownDurations)
            }
            .show()
    }

    companion object {
        private const val MIN_SPEAKER_COUNT = 1
        private const val MAX_SPEAKER_COUNT = 8
        private const val PROGRESS_MAX = 1000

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
