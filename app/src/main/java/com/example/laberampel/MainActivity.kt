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
import android.view.WindowManager
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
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
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.github.dhaval2404.colorpicker.MaterialColorPickerDialog
import com.github.dhaval2404.colorpicker.model.ColorShape
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.konovalov.vad.silero.config.Mode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private lateinit var ivListening: ImageView
    private lateinit var tvElapsed: TextView
    private lateinit var tvElapsedCaption: TextView
    private lateinit var setupBlock: LinearLayout
    private lateinit var speakerCountChips: ChipGroup
    private lateinit var btnNewSession: MaterialButton
    private lateinit var tvListLabel: TextView
    private lateinit var speakerListContainer: LinearLayout
    private lateinit var settings: AppSettings
    private lateinit var profileStore: SpeakerProfileStore

    private var settingsMenuItem: MenuItem? = null

    private var isSessionRunning = false
    private var isSpeechDetected = false
    private var isBound = false
    private var boundService: AudioCaptureService? = null
    private var speakerCount = AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS
    private var dimRunnable: Runnable? = null

    // Elapsed-time display (DEVELOPMENT_PLAN.md §32). While running, ticks once a second from the
    // service's own start timestamp; on stop the final value is frozen here so the summary can
    // show how long the session was (and survives rotation via instance state).
    private var elapsedJob: Job? = null
    private var lastKnownElapsedMs: Long = 0L

    // The pulsing listening indicator: slow breathing while quiet, solid in the primary colour
    // while someone speaks. Replaces spelling "silence"/"speech detected" out in the status line,
    // which read like a debug message from across the table (§32).
    private var listeningPulse: ValueAnimator? = null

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
    // changes between restarts, UNLESS that speaker was explicitly remembered (§11.2), in which
    // case AudioCaptureService seeds their slot from their saved voice embedding and
    // onServiceConnected below restores their name (and color, see speakerColors) from that same
    // seeded profile -- fixed 2026-09-05, this comment used to (incorrectly, by the time §11.2
    // shipped) describe that restoration as not yet possible.
    private val speakerNames = mutableMapOf<Int, String>()

    // Per-speaker display color override (DEVELOPMENT_PLAN.md), mirroring speakerNames: in-memory
    // only unless the speaker is also remembered (§11.2), in which case it's persisted forever in
    // their SpeakerProfile via profileStore.updateColor and restored the same way as the name
    // above. speakerColor(slot) falls back to the fixed SPEAKER_COLORS palette cycle for any slot
    // with no override here.
    private val speakerColors = mutableMapOf<Int, Int>()

    // Cross-session remember/forget (DEVELOPMENT_PLAN.md §11.2). lastKnownCentroids mirrors
    // lastKnownDurations -- frozen at stop so "remember this speaker" still has something to
    // save from the session-summary view, not just while live. speakerProfileIdsBySlot seeds
    // from AudioCaptureService.seededProfileIds once on connect (fixed for the session, since the
    // clusterer only seeds before the first frame), then this Activity keeps it in sync itself as
    // the user remembers/forgets speakers mid-session, so reopening the rename dialog for the
    // same slot reflects the latest state instead of only what was true at session start.
    private var lastKnownCentroids: Map<Int, FloatArray> = emptyMap()
    private val speakerProfileIdsBySlot = mutableMapOf<Int, String>()

    // Explicitly canceled on stop so a late emission from the just-stopped service can't race
    // with (and overwrite) the frozen summary render.
    private var speechJob: Job? = null
    private var durationsJob: Job? = null
    private var centroidsJob: Job? = null
    private var blendedSlotsJob: Job? = null
    private var healthJob: Job? = null
    private var currentSpeakerJob: Job? = null

    // slot -> the row View already on screen for it (DEVELOPMENT_PLAN.md §29.4 W3). renderInto used
    // to removeAllViews() and rebuild every list from scratch on every completed segment, i.e.
    // roughly twice a second, *and* re-sort by duration -- so rows visibly flickered and swapped
    // places while people were still talking, which is the opposite of something you can glance at
    // across a table. Rows are now created once per slot and updated in place, in a stable order.
    private val speakerRows = mutableMapOf<Int, View>()
    private var currentSpeakerSlot: Int? = null

    /** Slots the app believes hold more than one person (DEVELOPMENT_PLAN.md §30.11). Cleared only
     * by starting a new session -- see AudioCaptureService.blendedSlots for why a flag is not
     * withdrawn mid-session. */
    private var blendedSlots: Set<Int> = emptySet()

    // Latest microphone health (DEVELOPMENT_PLAN.md §29.4 W4.2). Held here because the status
    // line has two independent inputs -- speech/silence and whether the mic is working at all --
    // and a health problem must win: "Listening -- silence" while another app holds the mic is
    // an actively misleading thing to show.
    private var captureHealth = AudioCaptureService.CaptureHealth.OK

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as AudioCaptureService.LocalBinder
            boundService = binder.getService()
            isBound = true
            isSessionRunning = true
            speakerProfileIdsBySlot.clear()
            speakerProfileIdsBySlot.putAll(binder.getService().seededProfileIds)
            // Restore each remembered speaker's name and color from their seeded profile, so a
            // recognized voice looks like the same speaker again instead of "Speaker N" until
            // manually renamed every session.
            binder.getService().seededProfiles.forEach { (slot, profile) ->
                speakerNames[slot] = profile.name
                profile.preferredColor?.let { speakerColors[slot] = it }
            }
            updateUiForRunningState()
            observeElapsedTime()
            observeSpeechState()
            observeSpeakerDurations()
            observeSpeakerCentroids()
            observeBlendedSlots()
            observeCaptureHealth()
            observeCurrentSpeaker()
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
        profileStore = SpeakerProfileStore(this)
        // Once per launch, per the design's retention policy (DEVELOPMENT_PLAN.md §11.2): a
        // remembered speaker not detected again within 5 days is auto-deleted. Cheap even if this
        // runs again after a rotation recreates the Activity -- it's a no-op once already swept.
        profileStore.sweepExpired()
        // And the one-off migration for the 2026-09-09 embedding-model change (§30.9): profiles
        // written by the previous model cannot be compared against the new one, so they are gone,
        // and saying so is part of the deal -- these exist only because someone explicitly
        // consented to them. Only shown when something was actually removed, and only once, since
        // the profiles are deleted by the same call.
        val purgedProfiles = profileStore.purgeForeignModel()
        if (purgedProfiles > 0 && savedInstanceState == null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.remembered_speakers_model_changed_title)
                .setMessage(resources.getQuantityString(
                    R.plurals.remembered_speakers_model_changed_body,
                    purgedProfiles,
                    purgedProfiles,
                ))
                .setPositiveButton(R.string.ok, null)
                .show()
        }

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))

        btnRecord = findViewById(R.id.btnRecord)
        tvStatus = findViewById(R.id.tvStatus)
        ivListening = findViewById(R.id.ivListening)
        tvElapsed = findViewById(R.id.tvElapsed)
        tvElapsedCaption = findViewById(R.id.tvElapsedCaption)
        setupBlock = findViewById(R.id.setupBlock)
        speakerCountChips = findViewById(R.id.speakerCountChips)
        btnNewSession = findViewById(R.id.btnNewSession)
        tvListLabel = findViewById(R.id.tvListLabel)
        speakerListContainer = findViewById(R.id.speakerListContainer)

        restoreInstanceState(savedInstanceState)
        buildSpeakerCountChips()
        updateUiForRunningState()

        btnRecord.setOnClickListener {
            if (isSessionRunning) {
                stopSession()
            } else {
                requestPermissionsThenStart()
            }
        }

        btnNewSession.setOnClickListener {
            clearForNewSession()
            updateUiForRunningState()
        }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        // Settings is reachable at any time now -- the clustering threshold applies live to a
        // running session (DEVELOPMENT_PLAN.md), unlike VAD sensitivity, which still only takes
        // effect at the next session start and is disabled inside the dialog itself while running.
        settingsMenuItem = menu.findItem(R.id.action_settings)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_for_the_room) {
            startActivity(Intent(this, ForTheRoomActivity::class.java))
            return true
        }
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
            // No running session to reconnect to (e.g. after a rotation while stopped) -- if a
            // summary was restored in onCreate, re-render it now instead of leaving the list
            // empty until the next state change.
            if (lastKnownDurations.isNotEmpty()) {
                showSessionSummary()
            }
        }
    }

    /**
     * A config change (e.g. rotation) recreates this Activity from scratch -- without this,
     * [speakerCount], [speakerNames], and the frozen session summary ([lastKnownDurations]) would
     * silently reset, since none of them are persisted anywhere else (the service only remembers
     * durations for a session that's still running; a stopped session's summary lives only here).
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_SPEAKER_COUNT, speakerCount)
        outState.putLong(STATE_ELAPSED_MS, lastKnownElapsedMs)
        outState.putIntArray(STATE_DURATION_SLOTS, lastKnownDurations.keys.toIntArray())
        outState.putLongArray(STATE_DURATION_VALUES, lastKnownDurations.values.toLongArray())
        outState.putIntArray(STATE_NAME_SLOTS, speakerNames.keys.toIntArray())
        outState.putStringArray(STATE_NAME_VALUES, speakerNames.values.toTypedArray())
        outState.putIntArray(STATE_COLOR_SLOTS, speakerColors.keys.toIntArray())
        outState.putIntArray(STATE_COLOR_VALUES, speakerColors.values.toIntArray())
    }

    private fun restoreInstanceState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        speakerCount = savedInstanceState.getInt(STATE_SPEAKER_COUNT, speakerCount)
        lastKnownElapsedMs = savedInstanceState.getLong(STATE_ELAPSED_MS, 0L)

        val durationSlots = savedInstanceState.getIntArray(STATE_DURATION_SLOTS) ?: IntArray(0)
        val durationValues = savedInstanceState.getLongArray(STATE_DURATION_VALUES) ?: LongArray(0)
        lastKnownDurations = durationSlots.indices.associate { durationSlots[it] to durationValues[it] }

        val nameSlots = savedInstanceState.getIntArray(STATE_NAME_SLOTS) ?: IntArray(0)
        val nameValues = savedInstanceState.getStringArray(STATE_NAME_VALUES) ?: emptyArray()
        speakerNames.clear()
        nameSlots.indices.forEach { speakerNames[nameSlots[it]] = nameValues[it] }

        val colorSlots = savedInstanceState.getIntArray(STATE_COLOR_SLOTS) ?: IntArray(0)
        val colorValues = savedInstanceState.getIntArray(STATE_COLOR_VALUES) ?: IntArray(0)
        speakerColors.clear()
        colorSlots.indices.forEach { speakerColors[colorSlots[it]] = colorValues[it] }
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
            .putExtra(AudioCaptureService.EXTRA_EXPECTED_SPEAKERS, speakerCount)
            .putExtra(AudioCaptureService.EXTRA_VAD_MODE, settings.vadMode.name)
            .putExtra(AudioCaptureService.EXTRA_CLUSTERING_THRESHOLD, settings.clusteringThreshold)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun stopSession() {
        boundService?.let { service ->
            if (service.sessionStartedAtMs > 0L) {
                lastKnownElapsedMs = System.currentTimeMillis() - service.sessionStartedAtMs
            }
        }
        elapsedJob?.cancel()
        speechJob?.cancel()
        durationsJob?.cancel()
        centroidsJob?.cancel()
        blendedSlotsJob?.cancel()
        healthJob?.cancel()
        currentSpeakerJob?.cancel()
        currentSpeakerSlot = null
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
                    isSpeechDetected = speechDetected
                    renderStatusLine()
                }
            }
        }
    }

    private fun observeCurrentSpeaker() {
        val service = boundService ?: return
        currentSpeakerJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.currentSpeakerSlot.collect { slot ->
                    val previous = currentSpeakerSlot
                    currentSpeakerSlot = slot
                    // Only restyle the two rows that can have changed, not the whole list.
                    listOfNotNull(previous, slot).distinct().forEach { changed ->
                        speakerRows[changed]?.let { applySpeakingHighlight(it, changed) }
                    }
                }
            }
        }
    }

    private fun observeCaptureHealth() {
        val service = boundService ?: return
        healthJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.captureHealth.collect { health ->
                    captureHealth = health
                    if (health == AudioCaptureService.CaptureHealth.FAILED) {
                        // The service has already given up on the capture loop; stop for real so
                        // the button, the notification and the foreground service don't keep
                        // claiming a session is running when it isn't.
                        stopSession()
                    }
                    renderStatusLine()
                }
            }
        }
    }

    /** A microphone problem outranks speech/silence: reporting "silence" when the platform is
     * feeding us zeros would be a confident lie about the one thing this app measures. */
    private fun renderStatusLine() {
        tvStatus.text = when {
            !isSessionRunning -> getString(R.string.status_stopped)
            captureHealth == AudioCaptureService.CaptureHealth.FAILED -> getString(R.string.status_mic_failed)
            captureHealth == AudioCaptureService.CaptureHealth.SILENCED -> getString(R.string.status_mic_silenced)
            else -> getString(R.string.status_listening)
        }
        renderListeningIndicator()
    }

    /** The speech/silence state, as an indicator rather than words: hidden unless the mic is
     * actually delivering audio, breathing slowly while quiet, solid and coloured while someone
     * is speaking. The state is still exposed to TalkBack through the content description. */
    private fun renderListeningIndicator() {
        val healthy = isSessionRunning && captureHealth == AudioCaptureService.CaptureHealth.OK
        if (!healthy) {
            listeningPulse?.cancel()
            listeningPulse = null
            ivListening.visibility = View.GONE
            return
        }
        ivListening.visibility = View.VISIBLE
        ivListening.contentDescription = getString(
            if (isSpeechDetected) R.string.listening_indicator_speech else R.string.listening_indicator_silence,
        )
        val tint = if (isSpeechDetected) {
            MaterialColors.getColor(ivListening, MaterialR.attr.colorPrimary)
        } else {
            MaterialColors.getColor(ivListening, MaterialR.attr.colorOnSurfaceVariant)
        }
        ivListening.imageTintList = ColorStateList.valueOf(tint)
        if (isSpeechDetected) {
            listeningPulse?.cancel()
            listeningPulse = null
            ivListening.alpha = 1f
        } else if (listeningPulse == null) {
            listeningPulse = ValueAnimator.ofFloat(0.3f, 1f).apply {
                duration = 900L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { ivListening.alpha = it.animatedValue as Float }
                start()
            }
        }
    }

    /** Ticks the big elapsed-time figure once a second from the service's start timestamp. */
    private fun observeElapsedTime() {
        val service = boundService ?: return
        elapsedJob?.cancel()
        elapsedJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val start = service.sessionStartedAtMs
                    if (start > 0L) tvElapsed.text = formatDuration(System.currentTimeMillis() - start)
                    delay(1_000L)
                }
            }
        }
    }

    /** Shows, hides and captions the elapsed-time block for the three screens: hidden before a
     * session, "session time" while it runs, and frozen with the speech total in the summary. */
    private fun renderElapsedBlock() {
        val showingSummary = !isSessionRunning && lastKnownDurations.isNotEmpty()
        when {
            isSessionRunning -> {
                tvElapsed.visibility = View.VISIBLE
                tvElapsedCaption.visibility = View.VISIBLE
                tvElapsedCaption.text = getString(R.string.elapsed_caption_running)
            }
            showingSummary -> {
                tvElapsed.visibility = View.VISIBLE
                tvElapsedCaption.visibility = View.VISIBLE
                tvElapsed.text = formatDuration(lastKnownElapsedMs)
                val speechMs = lastKnownDurations.filterValues { it >= MIN_DISPLAYED_DURATION_MS }.values.sum()
                tvElapsedCaption.text = getString(R.string.elapsed_caption_summary, formatDuration(speechMs))
            }
            else -> {
                tvElapsed.visibility = View.GONE
                tvElapsedCaption.visibility = View.GONE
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

    /**
     * Surfaces "this row might be two people" (DEVELOPMENT_PLAN.md §30.11). Only the affected rows
     * are re-rendered, and only when the set actually changes, so a session that never triggers it
     * pays nothing and one that does doesn't redraw the list.
     */
    private fun observeBlendedSlots() {
        val service = boundService ?: return
        blendedSlotsJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.blendedSlots.collect { slots ->
                    val newlyFlagged = slots - blendedSlots
                    blendedSlots = slots
                    newlyFlagged.forEach { slot ->
                        speakerRows[slot]?.findViewById<TextView>(R.id.speakerRowBlendHint)?.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun observeSpeakerCentroids() {
        val service = boundService ?: return
        centroidsJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                service.speakerCentroids.collect { centroids -> lastKnownCentroids = centroids }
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
        lastKnownElapsedMs = 0L
        lastKnownCentroids = emptyMap()
        speakerProfileIdsBySlot.clear()
        // speakerNames deliberately NOT cleared here -- see its own doc comment: names persist
        // across a Stop -> Start cycle, only the durations reset for the new recording.
        tvListLabel.visibility = View.GONE
        speakerListContainer.removeAllViews()
        speakerRows.clear()
        currentSpeakerSlot = null
        blendedSlots = emptySet()
    }

    private fun displayNameFor(slot: Int): String =
        speakerNames[slot] ?: getString(R.string.speaker_row_format, slot + 1)

    /** Renders [durationsMs] as proportional per-speaker bars, or the empty-state placeholder.
     *
     * Filters out any slot with less than [MIN_DISPLAYED_DURATION_MS] of accumulated speech
     * before rendering (DEVELOPMENT_PLAN.md §17): confirmed empirically, not assumed, that a
     * clusterer given more capacity than there are genuinely distinct voices fills the remainder
     * with *something* -- background noise, an echo, a mis-clustered sliver of real speech --
     * rather than leaving it unused. Real usage feedback (2026-09-04): "some noises were tracked
     * as another voice, which then went unused but still showed up." Percentages are computed
     * over only the *visible* speakers' total, not [durationsMs]'s full total, so what's shown
     * still sums to 100% instead of silently including a hidden slot's share.
     *
     * Since §29.4 W2 the speaker count is a prior rather than a cap, so this filter is no longer
     * the only thing standing between a noise blip and a phantom row -- the clusterer itself is
     * now reluctant to create one. It stays because the two guard different things: the prior
     * governs whether a cluster is *created*, this governs whether a barely-used one is *shown*. */
    private fun renderInto(durationsMs: Map<Int, Long>) {
        val visible = durationsMs.filterValues { it >= MIN_DISPLAYED_DURATION_MS }
        if (visible.isEmpty()) {
            speakerListContainer.removeAllViews()
            speakerRows.clear()
            speakerListContainer.addView(
                placeholderTextView(
                    if (isSessionRunning) R.string.speaker_warming_up else R.string.speaker_empty_state,
                ),
            )
            return
        }

        // Drop any footer/placeholder views and rows for slots that no longer qualify, but keep
        // the surviving rows themselves -- rebuilding them is what made the list flicker.
        val keep = speakerRows.filterKeys { it in visible.keys }
        speakerListContainer.removeAllViews()
        speakerRows.clear()
        speakerRows.putAll(keep)

        val total = visible.values.sum().coerceAtLeast(1L)
        // Stable order by slot, deliberately, rather than sorted by share: a table-top display
        // that reorders itself while people are still talking is hard to read and easy to
        // misread, and the bar lengths already say who is dominating. §29.4 W3 left this as the
        // owner's call; this is the calmer default and is a one-line change to revisit.
        visible.entries.sortedBy { it.key }.forEach { (slot, ms) ->
            val fraction = ms.toFloat() / total.toFloat()
            val row = speakerRows[slot] ?: buildSpeakerRow(slot).also { speakerRows[slot] = it }
            updateSpeakerRow(row, slot, ms, fraction)
            speakerListContainer.addView(row)
        }
        // Two different situations, two different (honest) messages -- see §29.4 W2. Exceeding
        // the user's own estimate is no longer a limit being hit, it's just information: the
        // count is a prior now, and the clusterer is allowed to overrule it when a voice is
        // clearly distinct. Only the absolute hard limit still causes the old fold-into-nearest
        // behavior, and only that one is worth warning about. Both are checked against the real
        // (unfiltered) slot count where that's what matters, since that reflects what the
        // clusterer is actually doing regardless of the display filter above.
        if (durationsMs.size >= OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS) {
            speakerListContainer.addView(
                placeholderTextView(
                    R.string.speaker_limit_reached_hint,
                    subtle = true,
                    OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS,
                ),
            )
        } else if (visible.size > speakerCount) {
            speakerListContainer.addView(
                placeholderTextView(R.string.speaker_more_than_expected_hint, subtle = true),
            )
        }
    }

    /** Builds the persistent view for one speaker slot. Content that changes as the session runs
     * (name, duration, percentage, bar length, colour, the speaking highlight) is deliberately NOT
     * set here -- see [updateSpeakerRow] -- so a row can be built once and then mutated in place
     * rather than rebuilt on every segment (DEVELOPMENT_PLAN.md §29.4 W3). */
    private fun buildSpeakerRow(slot: Int): View {
        val card = MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            radius = dp(12).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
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
            id = R.id.speakerRowName
            setTextAppearance(MaterialR.style.TextAppearance_Material3_TitleMedium)
        }
        val editIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_edit_24)
            imageTintList = ColorStateList.valueOf(
                MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant),
            )
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(6) }
        }
        nameRow.addView(nameView)
        nameRow.addView(editIcon)
        val detailView = TextView(this).apply {
            id = R.id.speakerRowDetail
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodyMedium)
            setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
        }
        header.addView(nameRow)
        header.addView(detailView)

        val progress = LinearProgressIndicator(this).apply {
            id = R.id.speakerRowBar
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            isIndeterminate = false
            max = PROGRESS_MAX
            trackCornerRadius = dp(4)
            trackColor = MaterialColors.getColor(this, MaterialR.attr.colorSurfaceVariant)
        }

        // "Might be two people" (DEVELOPMENT_PLAN.md §30.11). Created with every row and simply
        // hidden, so raising it later does not relayout the list or make it flicker -- the same
        // reason rows themselves are reused rather than rebuilt.
        val blendHint = TextView(this).apply {
            id = R.id.speakerRowBlendHint
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
            text = getString(R.string.speaker_row_might_be_two_people)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        content.addView(header)
        content.addView(progress)
        content.addView(blendHint)
        card.addView(content)
        return card
    }

    /** Pushes current values into an existing row. Setting the bar with `setProgressCompat(…,
     * animated = true)` rather than assigning `progress` is what turns a jump into a glide, which
     * is most of what makes the running list feel calm rather than twitchy. */
    private fun updateSpeakerRow(row: View, slot: Int, ms: Long, fraction: Float) {
        val name = displayNameFor(slot)
        row.findViewById<TextView>(R.id.speakerRowName).text = name
        row.contentDescription = getString(R.string.speaker_rename_content_description, name)
        row.findViewById<TextView>(R.id.speakerRowDetail).text = getString(
            R.string.speaker_row_detail_format,
            formatDuration(ms),
            (fraction * 100).roundToInt(),
        )
        row.findViewById<LinearProgressIndicator>(R.id.speakerRowBar).apply {
            setIndicatorColor(speakerColor(slot))
            setProgressCompat((fraction.coerceIn(0f, 1f) * PROGRESS_MAX).roundToInt(), true)
        }
        row.findViewById<TextView>(R.id.speakerRowBlendHint).visibility =
            if (slot in blendedSlots) View.VISIBLE else View.GONE
        applySpeakingHighlight(row, slot)
    }

    /** Marks the row of whoever is speaking right now. Uses the speaker's own colour for the
     * outline rather than a generic accent, so the highlight reinforces the identity the bar
     * already encodes instead of competing with it. */
    private fun applySpeakingHighlight(row: View, slot: Int) {
        val speaking = isSessionRunning && currentSpeakerSlot == slot
        (row as? MaterialCardView)?.apply {
            strokeWidth = if (speaking) dp(2) else dp(1)
            strokeColor = if (speaking) {
                speakerColor(slot)
            } else {
                MaterialColors.getColor(this, MaterialR.attr.colorOutlineVariant)
            }
        }
    }

    private fun placeholderTextView(
        @StringRes resId: Int,
        subtle: Boolean = false,
        vararg formatArgs: Any,
    ): TextView =
        TextView(this).apply {
            text = if (formatArgs.isEmpty()) getString(resId) else getString(resId, *formatArgs)
            setTextAppearance(
                if (subtle) MaterialR.style.TextAppearance_Material3_BodySmall
                else MaterialR.style.TextAppearance_Material3_BodyMedium,
            )
            setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
            // Centred to match the status line and privacy note above it: these placeholders are
            // read at arm's length across a table, where a single left-aligned line under centred
            // text reads as a layout mistake (DEVELOPMENT_PLAN.md §29.4 W3).
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            if (subtle) setPadding(0, dp(8), 0, 0)
        }

    private fun speakerColor(slot: Int): Int =
        speakerColors[slot] ?: ContextCompat.getColor(this, SPEAKER_COLORS[slot % SPEAKER_COLORS.size])

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return "%d:%02d".format(minutes, seconds)
    }

    /**
     * One chip per plausible group size instead of a +/- stepper (DEVELOPMENT_PLAN.md §29.4 W3).
     * A stepper makes the person press a small button up to five times to say something they
     * already know; a row of chips is one tap, reads from a metre away, and shows the whole range
     * at once. Built in code rather than in XML so the range stays tied to
     * [OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS] instead of being seven hand-written copies that
     * can drift from it.
     */
    private fun buildSpeakerCountChips() {
        speakerCountChips.removeAllViews()
        for (count in MIN_SPEAKER_COUNT..MAX_SPEAKER_COUNT) {
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = count.toString()
                isCheckable = true
                isChecked = count == speakerCount
                contentDescription = getString(R.string.speaker_count_chip_description, count)
                tag = count
                setTextAppearanceResource(
                    com.google.android.material.R.style.TextAppearance_Material3_TitleMedium,
                )
                setOnClickListener {
                    speakerCount = count
                    // The count is only read when a session starts, so changing it mid-session
                    // would silently do nothing -- hence the chips being disabled while running.
                }
            }
            speakerCountChips.addView(chip)
        }
    }

    private fun syncSpeakerCountChips() {
        for (index in 0 until speakerCountChips.childCount) {
            val chip = speakerCountChips.getChildAt(index) as? Chip ?: continue
            chip.isChecked = chip.tag == speakerCount
            chip.isEnabled = !isSessionRunning
        }
    }

    /**
     * Tabletop dimming (DEVELOPMENT_PLAN.md §29.4 W3): with [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]
     * held for a whole conversation, a phone lying face-up burns its screen at full brightness for
     * 45 minutes. After [DIM_AFTER_MS] of a running session the window's brightness drops -- the
     * percentages stay perfectly readable in a normally-lit room -- and any touch brings it back
     * and restarts the timer. Off when no session is running, and skippable in Settings.
     */
    private fun scheduleDim() {
        cancelDim()
        if (!isSessionRunning || !settings.dimWhileRunning) return
        dimRunnable = Runnable { applyScreenBrightness(DIMMED_BRIGHTNESS) }.also {
            window.decorView.postDelayed(it, DIM_AFTER_MS)
        }
    }

    private fun cancelDim() {
        dimRunnable?.let { window.decorView.removeCallbacks(it) }
        dimRunnable = null
    }

    private fun applyScreenBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (window.attributes.screenBrightness != BRIGHTNESS_OVERRIDE_NONE) {
            applyScreenBrightness(BRIGHTNESS_OVERRIDE_NONE)
        }
        scheduleDim()
    }

    private fun updateUiForRunningState() {
        val label = getString(if (isSessionRunning) R.string.stop else R.string.record)
        btnRecord.text = label
        // TalkBack reads contentDescription over visible text when both are set -- without this,
        // a screen reader would always announce "record" even while the button reads "Stop".
        btnRecord.contentDescription = label
        btnRecord.setIconResource(if (isSessionRunning) R.drawable.ic_stop_24 else R.drawable.ic_mic_24)
        // Before / during / after are three different screens made of the same views
        // (DEVELOPMENT_PLAN.md §29.4 W3). Before: the question and the count chips, nothing else.
        // During: the live list, with the question gone -- it has been answered. After: the frozen
        // summary plus one way out of it.
        val showingSummary = !isSessionRunning && lastKnownDurations.isNotEmpty()
        setupBlock.visibility = if (isSessionRunning || showingSummary) View.GONE else View.VISIBLE
        btnNewSession.visibility = if (showingSummary) View.VISIBLE else View.GONE
        syncSpeakerCountChips()
        renderElapsedBlock()
        // The phone is meant to lie on the table for the whole conversation (DEVELOPMENT_PLAN.md
        // §29.4 W3/W4): letting the screen time out hides the very thing people are watching, and
        // makes it look like the app stopped. Cleared on stop so a finished session doesn't hold
        // the screen awake indefinitely.
        if (isSessionRunning) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            scheduleDim()
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            cancelDim()
            applyScreenBrightness(BRIGHTNESS_OVERRIDE_NONE)
            captureHealth = AudioCaptureService.CaptureHealth.OK
            isSpeechDetected = false
        }
        renderStatusLine()
    }

    private fun showSettingsDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_settings, null)
        val rgVadMode = dialogView.findViewById<RadioGroup>(R.id.rgVadMode)
        val knobThreshold = dialogView.findViewById<RotaryKnobView>(R.id.knobThreshold)
        val tvThresholdHint = dialogView.findViewById<TextView>(R.id.tvThresholdHint)
        val tvRememberedSpeakersCount = dialogView.findViewById<TextView>(R.id.tvRememberedSpeakersCount)
        val btnWipeRememberedSpeakers = dialogView.findViewById<MaterialButton>(R.id.btnWipeRememberedSpeakers)
        val btnOpenSourceLicenses = dialogView.findViewById<MaterialButton>(R.id.btnOpenSourceLicenses)
        btnOpenSourceLicenses.setOnClickListener {
            startActivity(Intent(this, OpenSourceLicensesActivity::class.java))
        }

        fun renderRememberedSpeakersCount() {
            tvRememberedSpeakersCount.text = getString(
                R.string.settings_remembered_speakers_count,
                profileStore.count,
                SpeakerProfileStore.MAX_PROFILES,
            )
        }
        renderRememberedSpeakersCount()
        btnWipeRememberedSpeakers.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_wipe_remembered_speakers_confirm_title)
                .setMessage(R.string.settings_wipe_remembered_speakers_confirm_body)
                .setPositiveButton(R.string.settings_wipe_confirm_action) { _, _ ->
                    profileStore.wipeAll()
                    // Also revert any slot's display name and color back to the defaults if they
                    // came from a now-wiped remembered profile -- otherwise they stay on screen
                    // with nothing that looks wiped, which reads as "the wipe didn't work" (real
                    // feedback from testing this on-device). A name/color set for a speaker who
                    // was never remembered is untouched, same as speakerProfileIdsBySlot itself
                    // only ever tracked remembered slots.
                    speakerProfileIdsBySlot.keys.forEach { slot ->
                        speakerNames.remove(slot)
                        speakerColors.remove(slot)
                    }
                    speakerProfileIdsBySlot.clear()
                    renderRememberedSpeakersCount()
                    renderInto(lastKnownDurations)
                }
                .setNegativeButton(R.string.settings_cancel, null)
                .show()
        }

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

        // VAD sensitivity is still read only at AudioCaptureService.onStartCommand -- a
        // mid-session change to it wouldn't do anything, so the control stays disabled while
        // running, unlike the threshold knob below.
        rgVadMode.isEnabled = !isSessionRunning
        for (i in 0 until rgVadMode.childCount) rgVadMode.getChildAt(i).isEnabled = !isSessionRunning

        rgVadMode.check(modeToRadioId(settings.vadMode))
        knobThreshold.value = settings.clusteringThreshold
        tvThresholdHint.setText(
            if (isSessionRunning) R.string.settings_threshold_applies_live else R.string.settings_applies_next_session,
        )
        knobThreshold.onValueChanged = { value ->
            // Threshold is live: applies to a running session immediately, not gated behind the
            // dialog's own Save button the way VAD mode still is (DEVELOPMENT_PLAN.md).
            if (isSessionRunning) {
                settings.clusteringThreshold = value
                boundService?.updateClusteringThreshold(value)
            }
        }

        dialogView.findViewById<MaterialCheckBox>(R.id.cbDimWhileRunning).apply {
            isChecked = settings.dimWhileRunning
            setOnCheckedChangeListener { _, checked ->
                settings.dimWhileRunning = checked
                // Live, like the threshold knob: someone who turns dimming off mid-session means
                // "stop dimming now", not "stop dimming next time".
                if (checked) scheduleDim() else { cancelDim(); applyScreenBrightness(BRIGHTNESS_OVERRIDE_NONE) }
            }
        }

        // Debug-build-only field-test toggle (DEVELOPMENT_PLAN.md) -- BuildConfig.DEBUG, not the
        // separate ENABLE_PROFILING flag AudioCaptureService checks, since this is purely about
        // whether the *control* is shown at all, not whether logging is structurally possible
        // (which BatteryThermalProfiler's per-build-type source sets already guarantee). Appended
        // programmatically rather than duplicating dialog_settings.xml into a debug-only layout
        // variant, since it's the one row that differs.
        if (BuildConfig.DEBUG) {
            (dialogView as LinearLayout).addView(
                MaterialCheckBox(this).apply {
                    text = getString(R.string.settings_profiling_toggle)
                    isChecked = settings.profilingEnabled
                    setOnCheckedChangeListener { _, checked -> settings.profilingEnabled = checked }
                },
            )
            // §29.4 W1.4's on-device half: recording the same room once per microphone path is
            // the whole experiment, so it must be switchable between sessions without a rebuild.
            // Debug-only on purpose -- "audio source" is exactly the internal vocabulary the §29.4
            // W3 copy pass took out of the product UI.
            dialogView.addView(
                TextView(this).apply {
                    text = getString(R.string.settings_audio_source_label)
                    setPadding(0, dp(16), 0, 0)
                },
            )
            dialogView.addView(
                RadioGroup(this).apply {
                    orientation = RadioGroup.VERTICAL
                    AppSettings.SELECTABLE_AUDIO_SOURCES.forEachIndexed { index, source ->
                        addView(
                            MaterialRadioButton(this@MainActivity).apply {
                                id = View.generateViewId()
                                text = AUDIO_SOURCE_LABELS[index]
                                minHeight = dp(48)
                                isChecked = settings.audioSource == source
                                setOnCheckedChangeListener { _, checked ->
                                    if (checked) settings.audioSource = source
                                }
                            },
                        )
                    }
                },
            )
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings)
            .setView(dialogView)
            .setPositiveButton(R.string.settings_save) { _, _ ->
                settings.vadMode = radioIdToMode(rgVadMode.checkedRadioButtonId)
                settings.clusteringThreshold = knobThreshold.value
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .setNeutralButton(R.string.settings_reset) { _, _ -> settings.resetToDefaults() }
            .show()
    }

    /** Tap-to-rename a speaker card (DEVELOPMENT_PLAN.md §11.1) -- in-memory for this session only,
     * plus the cross-session remember/forget entry point (§11.2). */
    private fun showRenameSpeakerDialog(slot: Int) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_rename_speaker, null)
        val etName = dialogView.findViewById<TextInputEditText>(R.id.etSpeakerName)
        val btnRemember = dialogView.findViewById<MaterialButton>(R.id.btnRememberSpeaker)
        val btnSpeakerColor = dialogView.findViewById<MaterialButton>(R.id.btnSpeakerColor)
        etName.setText(speakerNames[slot])
        etName.setSelection(etName.text?.length ?: 0)

        fun currentDisplayName() =
            etName.text?.toString()?.trim()?.ifEmpty { null } ?: displayNameFor(slot)

        fun renderRememberButton() {
            btnRemember.text = getString(
                if (speakerProfileIdsBySlot.containsKey(slot)) R.string.speaker_forget_action
                else R.string.speaker_remember_action,
            )
        }
        renderRememberButton()

        // Color swatch shown as the button's own icon tint -- see it before you tap it, same as
        // any color-picker entry point.
        fun renderSpeakerColorButton() {
            btnSpeakerColor.iconTint = ColorStateList.valueOf(speakerColor(slot))
        }
        renderSpeakerColorButton()

        btnSpeakerColor.setOnClickListener {
            MaterialColorPickerDialog.Builder(this)
                .setTitle(getString(R.string.speaker_color_picker_title, currentDisplayName()))
                .setColorShape(ColorShape.CIRCLE)
                .setDefaultColor(speakerColor(slot))
                .setColorListener { color, _ ->
                    speakerColors[slot] = color
                    renderSpeakerColorButton()
                    // Already remembered -- persist the new color as the "forever" one right
                    // away, same as picking a color after remembering would.
                    speakerProfileIdsBySlot[slot]?.let { profileId -> profileStore.updateColor(profileId, color) }
                    renderInto(lastKnownDurations)
                }
                .show()
        }

        btnRemember.setOnClickListener {
            val existingProfileId = speakerProfileIdsBySlot[slot]
            if (existingProfileId != null) {
                showForgetSpeakerDialog(currentDisplayName()) {
                    profileStore.delete(existingProfileId)
                    speakerProfileIdsBySlot.remove(slot)
                    // Revert the display name and color too, not just the remembered-profile
                    // bookkeeping -- otherwise the card still shows the old name/color with
                    // nothing that looks forgotten. Clear the text field as well as the backing
                    // map, so the outer dialog's own "Save" button (which re-reads etName's
                    // current text) can't silently re-commit the name we just cleared.
                    speakerNames.remove(slot)
                    speakerColors.remove(slot)
                    etName.setText("")
                    renderRememberButton()
                    renderInto(lastKnownDurations)
                }
            } else {
                showRememberSpeakerConsentDialog(currentDisplayName()) {
                    val embedding = lastKnownCentroids[slot]
                    if (embedding == null) {
                        // Shouldn't happen -- this button only exists once a slot has produced a
                        // row, which requires at least one embedding -- but fail closed rather
                        // than save nothing under a name.
                        return@showRememberSpeakerConsentDialog
                    }
                    // Carry over an already-chosen session-only color so it becomes the
                    // "forever" one from the moment of remembering, instead of requiring a
                    // second color pick right after this one.
                    val savedId = profileStore.save(currentDisplayName(), embedding, preferredColor = speakerColors[slot])
                    if (savedId != null) {
                        speakerProfileIdsBySlot[slot] = savedId
                        renderRememberButton()
                    } else {
                        MaterialAlertDialogBuilder(this)
                            .setMessage(
                                getString(R.string.remember_speaker_limit_reached, SpeakerProfileStore.MAX_PROFILES),
                            )
                            .setPositiveButton(R.string.ok, null)
                            .show()
                    }
                }
            }
        }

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

    /** The GDPR-style consent step required before any voice is ever remembered across sessions
     * (DEVELOPMENT_PLAN.md §11.2, per the owner's explicit design): on-device only, only with the
     * recorded person's consent, auto-deleted after 5 days unseen, and an explicit recommendation
     * against remembering anyone but the phone's own owner or any child. [onConfirmed] only runs
     * if the consent checkbox was checked. */
    private fun showRememberSpeakerConsentDialog(name: String, onConfirmed: () -> Unit) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_remember_speaker_consent, null)
        val checkbox = dialogView.findViewById<MaterialCheckBox>(R.id.cbRememberSpeakerConsent)
        checkbox.text = getString(R.string.remember_speaker_consent_checkbox, name)
        dialogView.findViewById<TextView>(R.id.tvRememberSpeakerConsentBody).text =
            getString(R.string.remember_speaker_consent_body, SpeakerProfileStore.RETENTION_DAYS)

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.remember_speaker_consent_title, name))
            .setView(dialogView)
            .setPositiveButton(R.string.remember_speaker_confirm) { _, _ ->
                if (checkbox.isChecked) onConfirmed()
            }
            .setNegativeButton(R.string.settings_cancel, null)
            .show()
    }

    private fun showForgetSpeakerDialog(name: String, onConfirmed: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.speaker_forget_title, name))
            .setMessage(getString(R.string.speaker_forget_body, name))
            .setPositiveButton(R.string.speaker_forget_confirm) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.settings_cancel, null)
            .show()
    }

    companion object {
        // This stepper is the user's *estimate*, not a cap, since §29.4 W2 -- overshooting it no
        // longer forces the clusterer to manufacture that many speakers (§28's dominant finding),
        // and undershooting no longer locks a real person out of their own slot. The upper bound
        // is the absolute tracking limit, referenced rather than duplicated so the two can't drift.
        // The chip row starts at two: one person is not a conversation, and the app has nothing
        // to say about it. (It was 1 while this was a +/- stepper, where excluding it would have
        // looked like a bug.)
        private const val MIN_SPEAKER_COUNT = 2

        // Long enough that it never fires during the fiddly first minutes of a session, short
        // enough to matter over the 45-minute run §29.4 W4 wants to profile.
        private const val DIM_AFTER_MS = 3 * 60 * 1000L
        // Not zero: the screen must stay readable across the table, just not blazing.
        private const val DIMMED_BRIGHTNESS = 0.08f
        private const val BRIGHTNESS_OVERRIDE_NONE = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

        // Parallel to AppSettings.SELECTABLE_AUDIO_SOURCES. Not localised: this control only ever
        // appears in a debug build, and the names are the platform's own.
        private val AUDIO_SOURCE_LABELS = listOf("VOICE_RECOGNITION (default)", "UNPROCESSED", "MIC")
        private val MAX_SPEAKER_COUNT = OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS
        private const val PROGRESS_MAX = 1000

        // DEVELOPMENT_PLAN.md §17: a slot needs at least this much accumulated speech before it's
        // shown as a speaker row at all -- chosen as "clearly more than a single short noise/echo
        // blip" (individual segments are at most 2s, SegmentAccumulator.MAX_SEGMENT_S) without
        // hiding a genuinely brief real speaker for long. Not empirically swept the way the
        // clustering threshold/segment-length constants were (§17's sweep found segment length
        // *doesn't* fix over-fragmentation) -- this is a display-only UX judgment call, safe to
        // retune without touching the clustering pipeline itself. Deliberately the *same* value
        // as AudioCaptureService.EVICTABLE_SLOT_DURATION_MS, not just an equal literal -- see that
        // constant's own doc comment for why the two must stay equal.
        private val MIN_DISPLAYED_DURATION_MS = AudioCaptureService.EVICTABLE_SLOT_DURATION_MS

        private const val STATE_SPEAKER_COUNT = "speakerCount"
        private const val STATE_ELAPSED_MS = "lastKnownElapsedMs"
        private const val STATE_DURATION_SLOTS = "lastKnownDurations.slots"
        private const val STATE_DURATION_VALUES = "lastKnownDurations.values"
        private const val STATE_NAME_SLOTS = "speakerNames.slots"
        private const val STATE_NAME_VALUES = "speakerNames.values"
        private const val STATE_COLOR_SLOTS = "speakerColors.slots"
        private const val STATE_COLOR_VALUES = "speakerColors.values"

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
