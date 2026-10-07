package com.example.laberampel

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.konovalov.vad.silero.config.Mode
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Things only the Activity can do, asked for by the ViewModel. */
sealed interface MainEvent {
    /** The service gave up on the capture loop (CaptureHealth.FAILED): stop for real, so the
     * button, the notification and the foreground service don't keep claiming a session is
     * running when it isn't (§29.4 W4.2). */
    data object StopSession : MainEvent
}

/** A dialog on top of the screen -- or on top of the rename dialog, for the ones it opens. */
sealed interface MainOverlay {
    data object ColorPicker : MainOverlay
    data class Consent(val name: String) : MainOverlay
    data class Forget(val name: String) : MainOverlay
    data object RememberLimit : MainOverlay
    data object WipeConfirm : MainOverlay
    data class MicDenied(val canAskAgain: Boolean) : MainOverlay
    data class ProfilesPurged(val count: Int) : MainOverlay
}

/**
 * The state behind [MainScreen] (DEVELOPMENT_PLAN.md §46.4) -- what `MainActivity` held in fields
 * until the Compose migration, as snapshot state, plus the collectors over [AudioCaptureService]'s
 * flows. Survives a rotation by being a ViewModel; the summary, names and colours also ride in the
 * [SavedStateHandle] under the keys `onSaveInstanceState` used, so process death loses nothing it
 * did not lose before. Enrolment seeds are deliberately NOT here or there: a saved-state Bundle
 * can be written to disk by the platform, and an embedding must never be (§34.4); they live in
 * [EnrolmentSession], mirrored for display by [enrolment].
 *
 * The Activity owns what needs an Activity: binding, permissions, window flags, Intents. It hands
 * the bound service in through [onServiceConnected] and takes it away in [detachService].
 */
class MainViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application), MainScreenModel {

    private val settings = AppSettings(application)
    private val profileStore = SpeakerProfileStore(application)

    /** Whether the adult/child classifier asset is in this build (§34.6); decides whether the
     * mode chip can be chosen at all. */
    override val classifierAvailable: Boolean = AdultChildClassifier.isAvailable(application)

    // ----- Session state -------------------------------------------------------------------------

    override var isSessionRunning by mutableStateOf(false)
        private set
    override var isSpeechDetected by mutableStateOf(false)
        private set
    override var captureHealth by mutableStateOf(AudioCaptureService.CaptureHealth.OK)
        private set

    /** The microphone was refused (§40): the status line says so until a session starts. */
    override var permissionDenied by mutableStateOf(false)
        private set

    override var speakerCount by mutableIntStateOf(savedState[STATE_SPEAKER_COUNT] ?: AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS)
        private set

    /** The mode of the running session, or of the last one while its summary is shown; null
     * before any session. Read from the service on connect so a recreated screen agrees. */
    override var lastRunMode by mutableStateOf(savedState.get<String>(STATE_LAST_RUN_MODE)?.let { runCatching { SessionMode.valueOf(it) }.getOrNull() })
        private set

    // The last values seen while running -- frozen and displayed as the session summary after
    // stop, instead of being cleared away (Phase 3). Turns, loudness and the level-only share
    // above the line are frozen the same way (§34.5).
    override var lastKnownDurations by mutableStateOf(restoreDurations())
        private set
    override var lastKnownTurns by mutableStateOf(restoreTurns())
        private set
    override var lastKnownLoudness by mutableStateOf(restoreLoudness())
        private set
    override var lastKnownLevelDb by mutableFloatStateOf(LoudnessMeter.SILENCE_DBFS)
        private set
    override var lastKnownAboveLineFraction by mutableFloatStateOf(savedState[STATE_ABOVE_LINE_FRACTION] ?: 0f)
        private set
    override var lastKnownElapsedMs by mutableLongStateOf(savedState[STATE_ELAPSED_MS] ?: 0L)
        private set

    /** The live figure, ticking once a second while running (§32). */
    override var liveElapsedMs by mutableLongStateOf(0L)
        private set

    override var quietSlots by mutableStateOf<Set<Int>>(emptySet())
        private set

    /** Slots the app believes hold more than one person (§30.11). Cleared only by a new session. */
    override var blendedSlots by mutableStateOf<Set<Int>>(emptySet())
        private set
    override var currentSpeakerSlot by mutableStateOf<Int?>(null)
        private set

    // User-assigned speaker names (§11.1) -- in memory, scoped to the app process, NOT to a single
    // session: they survive a Stop -> Start cycle deliberately (owner feedback 2026-09-04). A
    // heuristic, not a guaranteed identity match, unless the speaker was remembered (§11.2) or
    // enrolled (§34.4), in which case the service seeds their slot and onServiceConnected restores
    // their name and colour from the same source.
    override val speakerNames: SnapshotStateMap<Int, String> = mutableStateMapOf<Int, String>().also { it.putAll(restoreNames()) }

    // Per-speaker colour override, mirroring speakerNames; persisted only for remembered speakers
    // through SpeakerProfile.preferredColor.
    val speakerColors: SnapshotStateMap<Int, Int> = mutableStateMapOf<Int, Int>().also { it.putAll(restoreColors()) }

    // Cross-session remember/forget (§11.2): seeded from the service on connect, then kept in
    // sync here as the person remembers and forgets mid-session.
    override val speakerProfileIdsBySlot: SnapshotStateMap<Int, String> = mutableStateMapOf()
    private var lastKnownCentroids: Map<Int, FloatArray> = emptyMap()

    override var rememberedSpeakerCount by mutableIntStateOf(0)
        private set

    override val enrolment = EnrolmentTilesState()

    // ----- Settings, mirrored so the screen recomposes when they change ---------------------------

    override var sessionMode by mutableStateOf(settings.sessionMode)
        private set
    override var groupPreset by mutableStateOf(settings.groupPreset)
        private set
    override var clusteringThreshold by mutableFloatStateOf(settings.clusteringThreshold)
        private set
    override var vadMode by mutableStateOf(settings.vadMode)
        private set
    override var tooLoudLineDb by mutableFloatStateOf(settings.tooLoudLineDb)
        private set
    override var dimWhileRunning by mutableStateOf(settings.dimWhileRunning)
        private set
    override var chimeAboveLine by mutableStateOf(settings.chimeAboveLine)
        private set
    override var audioSource by mutableIntStateOf(settings.audioSource)
        private set
    override var profilingEnabled by mutableStateOf(settings.profilingEnabled)
        private set
    private val showLoudnessByMode = mutableStateMapOf<SessionMode, Boolean>().also { map ->
        SessionMode.entries.forEach { map[it] = settings.showLoudness(it) }
    }

    /** Table view (§34.7): the stored choice if there is one, else landscape -- the tabletop
     * orientation -- defaults to the ring and portrait to the list. */
    private var tableViewOverride by mutableStateOf(
        settings.tableView(isLandscape = true).let { landscapeAnswer ->
            if (landscapeAnswer == settings.tableView(isLandscape = false)) landscapeAnswer else null
        },
    )

    // ----- Dialogs ----------------------------------------------------------------------------------

    override var settingsOpen by mutableStateOf(false)
    override var renameSlot by mutableStateOf<Int?>(null)
        private set
    override var renameDraft by mutableStateOf("")
    override var overlay by mutableStateOf<MainOverlay?>(null)
        private set

    /** String resource ids for the screen's snackbar. */
    override val snackbars = Channel<Int>(Channel.BUFFERED)
    val events = Channel<MainEvent>(Channel.BUFFERED)

    // A Service is a Context, which lint flags in a ViewModel field; it is released in
    // detachService() (Activity.onStop) and onSessionStopping(), so it never outlives the
    // binding that handed it in.
    @SuppressLint("StaticFieldLeak")
    private var service: AudioCaptureService? = null
    private val collectors = mutableListOf<Job>()
    private var enrolmentJob: Job? = null

    init {
        // Once per launch, per the design's retention policy (§11.2): a remembered speaker not
        // detected again within 5 days is auto-deleted.
        profileStore.sweepExpired()
        // And the one-off migration for the 2026-09-09 embedding-model change (§30.9): profiles
        // written by the previous model cannot be compared against the new one, so they are gone,
        // and saying so is part of the deal -- these exist only because someone consented to them.
        val purged = profileStore.purgeForeignModel()
        if (purged > 0) overlay = MainOverlay.ProfilesPurged(purged)
        rememberedSpeakerCount = profileStore.count
        if (sessionMode == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) selectMode(SessionMode.VOICES)
    }

    // ----- Derived ----------------------------------------------------------------------------------

    /** The mode that governs what is on screen: the running/last session's, else the chosen one. */
    override fun effectiveMode(): SessionMode = lastRunMode ?: sessionMode

    fun hasSummary(): Boolean =
        lastKnownDurations.isNotEmpty() || (lastRunMode == SessionMode.LEVEL_ONLY && lastKnownElapsedMs > 0L)

    override fun showingSummary(): Boolean = !isSessionRunning && hasSummary()

    override fun tableViewFor(isLandscape: Boolean): Boolean = tableViewOverride ?: isLandscape

    override fun showLoudness(mode: SessionMode): Boolean = showLoudnessByMode[mode] ?: mode.showsLoudnessByDefault

    override fun displayNameFor(slot: Int): String {
        val app = getApplication<Application>()
        if (effectiveMode() == SessionMode.ADULTS_VS_CHILDREN) {
            return app.getString(if (slot == AdultChildClassifier.SLOT_CHILDREN) R.string.class_children else R.string.class_adults)
        }
        return speakerNames[slot] ?: app.getString(R.string.speaker_row_format, slot + 1)
    }

    override fun speakerColor(slot: Int): Int =
        speakerColors[slot] ?: SpeakerColorPicker.colorForSlot(getApplication(), slot)

    /** The status line's third input besides speech and health (§40). Cleared when a session starts. */
    fun micDenied(canAskAgain: Boolean) {
        permissionDenied = true
        overlay = MainOverlay.MicDenied(canAskAgain)
    }

    fun showSnackbar(messageRes: Int) {
        snackbars.trySend(messageRes)
    }

    // ----- Setup screen -----------------------------------------------------------------------------

    override fun selectMode(mode: SessionMode) {
        val chosen = if (mode == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) SessionMode.VOICES else mode
        settings.sessionMode = chosen
        sessionMode = chosen
    }

    override fun selectSpeakerCount(count: Int) {
        if (isSessionRunning) return
        speakerCount = count
        savedState[STATE_SPEAKER_COUNT] = count
    }

    /** Selecting a preset sets the knob (§34.3) and, like the knob, applies live to a running
     * session through the service. */
    override fun applyPreset(preset: GroupPreset) {
        val threshold = settings.applyGroupPreset(preset)
        service?.updateClusteringThreshold(threshold)
        syncThresholdFromSettings()
    }

    /** The knob while a session runs: live, not gated behind Save (§19). */
    override fun knobTurnedWhileRunning(value: Float) {
        if (!isSessionRunning) return
        settings.applyKnobThreshold(value)
        service?.updateClusteringThreshold(value)
        syncThresholdFromSettings()
    }

    /** The dialog's Save: VAD mode (next session) and the knob's value (§19). */
    override fun commitSettings(vadMode: Mode, knobValue: Float) {
        settings.vadMode = vadMode
        this.vadMode = vadMode
        settings.applyKnobThreshold(knobValue)
        syncThresholdFromSettings()
    }

    override fun resetSettings() {
        settings.resetToDefaults()
        syncAllFromSettings()
        if (sessionMode == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) selectMode(SessionMode.VOICES)
    }

    override fun updateDimWhileRunning(enabled: Boolean) {
        settings.dimWhileRunning = enabled
        dimWhileRunning = enabled
    }

    override fun setShowLoudness(enabled: Boolean) {
        val mode = effectiveMode()
        settings.setShowLoudness(mode, enabled)
        showLoudnessByMode[mode] = enabled
    }

    override fun updateChimeAboveLine(enabled: Boolean) {
        settings.chimeAboveLine = enabled
        chimeAboveLine = enabled
        service?.updateChimeAboveLine(enabled)
    }

    override fun updateAudioSource(source: Int) {
        settings.audioSource = source
        audioSource = source
    }

    override fun updateProfilingEnabled(enabled: Boolean) {
        settings.profilingEnabled = enabled
        profilingEnabled = enabled
    }

    override fun toggleTableView(isLandscape: Boolean) {
        val next = !tableViewFor(isLandscape)
        settings.setTableView(next)
        tableViewOverride = next
    }

    /** "This is too loud" (§34.5): the line becomes the room's level right now, for this device. */
    override fun setTooLoudLineToCurrentLevel() {
        val db = lastKnownLevelDb.coerceIn(AppSettings.MIN_LINE_DB, AppSettings.MAX_LINE_DB)
        settings.tooLoudLineDb = db
        tooLoudLineDb = db
        service?.updateTooLoudLine(db)
        showSnackbar(R.string.level_too_loud_set)
    }

    private fun syncThresholdFromSettings() {
        clusteringThreshold = settings.clusteringThreshold
        groupPreset = settings.groupPreset
    }

    private fun syncAllFromSettings() {
        sessionMode = settings.sessionMode
        vadMode = settings.vadMode
        tooLoudLineDb = settings.tooLoudLineDb
        dimWhileRunning = settings.dimWhileRunning
        chimeAboveLine = settings.chimeAboveLine
        audioSource = settings.audioSource
        profilingEnabled = settings.profilingEnabled
        SessionMode.entries.forEach { showLoudnessByMode[it] = settings.showLoudness(it) }
        tableViewOverride = null
        syncThresholdFromSettings()
    }

    // ----- Enrolment (§34.4) --------------------------------------------------------------------------

    /** Tiles with a recorded seed, in tile order, within the current count. */
    private fun enrolledTiles(): List<Int> = EnrolmentSession.seeds.keys.filter { it < speakerCount }.sorted()

    /** Records one tile's seed. The Activity has checked the microphone permission already. */
    fun startEnrolment(tile: Int) {
        if (isSessionRunning || enrolmentJob != null) return
        enrolment.setRecording(tile)
        val app = getApplication<Application>()
        enrolmentJob = viewModelScope.launch {
            var result: EnrolmentRecorder.Result? = null
            try {
                var lastShownMs = -1L
                result = EnrolmentRecorder(app).record { speechMs ->
                    // Called on the recorder's thread; a tenth of a second is plenty for a caption.
                    if (speechMs / 100 != lastShownMs / 100) {
                        lastShownMs = speechMs
                        viewModelScope.launch { if (enrolmentJob != null) enrolment.setRecording(tile, speechMs) }
                    }
                }
            } finally {
                enrolmentJob = null
                enrolment.setRecording(null)
            }
            if (result != null) {
                EnrolmentSession.seeds[tile] = result.seed
                enrolment.showStatus(tile, app.getString(R.string.enrolment_done))
            } else {
                enrolment.showStatus(tile, app.getString(R.string.enrolment_failed))
            }
            enrolment.refreshEnrolled()
        }
    }

    fun enrolmentPermissionMissing(tile: Int) {
        enrolment.showStatus(tile, getApplication<Application>().getString(R.string.enrolment_permission_needed))
    }

    /** A recording in progress on a tile would hold the microphone the session needs. */
    fun cancelEnrolment() {
        enrolmentJob?.cancel()
    }

    // ----- Session lifecycle, driven by the Activity ------------------------------------------------

    /** The Intent that starts [AudioCaptureService] with everything the setup screen chose. */
    fun buildStartIntent(): Intent {
        val app = getApplication<Application>()
        val mode = sessionMode.let { if (it == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) SessionMode.VOICES else it }
        permissionDenied = false
        clearForNewSession()
        lastRunMode = mode
        savedState[STATE_LAST_RUN_MODE] = mode.name
        val intent = Intent(app, AudioCaptureService::class.java)
            .putExtra(AudioCaptureService.EXTRA_EXPECTED_SPEAKERS, speakerCount)
            .putExtra(AudioCaptureService.EXTRA_VAD_MODE, settings.vadMode.name)
            .putExtra(AudioCaptureService.EXTRA_CLUSTERING_THRESHOLD, settings.clusteringThreshold)
            .putExtra(AudioCaptureService.EXTRA_SESSION_MODE, mode.name)
            .putExtra(AudioCaptureService.EXTRA_TOO_LOUD_LINE_DB, settings.tooLoudLineDb)
            .putExtra(AudioCaptureService.EXTRA_CHIME_ABOVE_LINE, settings.chimeAboveLine)
        if (mode == SessionMode.VOICES) {
            // Enrolment seeds (§34.4), tile order, only the tiles the count still covers. They
            // ride along in this in-process Intent and are never written anywhere.
            val seeds = enrolledTiles().map { EnrolmentSession.seeds.getValue(it) }
            if (seeds.isNotEmpty()) {
                intent.putExtra(AudioCaptureService.EXTRA_ENROLMENT_SEEDS, AudioCaptureService.packEnrolmentSeeds(seeds))
                intent.putExtra(AudioCaptureService.EXTRA_ENROLMENT_DIM, seeds.first().size)
            }
        }
        return intent
    }

    fun onServiceConnected(svc: AudioCaptureService) {
        service = svc
        isSessionRunning = true
        permissionDenied = false
        lastRunMode = svc.sessionMode
        savedState[STATE_LAST_RUN_MODE] = svc.sessionMode.name
        speakerProfileIdsBySlot.clear()
        speakerProfileIdsBySlot.putAll(svc.seededProfileIds)
        // Restore each remembered speaker's name and colour from their seeded profile, so a
        // recognised voice looks like the same speaker again instead of "Speaker N".
        svc.seededProfiles.forEach { (slot, profile) ->
            speakerNames[slot] = profile.name
            profile.preferredColor?.let { speakerColors[slot] = it }
        }
        applyEnrolmentNames(svc.enrolledSlotCount, svc.seededProfiles.size)
        persistNamesAndColors()
        startCollectors(svc)
    }

    fun onServiceDisconnected() {
        service = null
    }

    /** The Activity is stopping: keep the session, stop watching it (the old
     * `repeatOnLifecycle(STARTED)`). The next `onServiceConnected` starts the collectors again. */
    fun detachService() {
        stopCollectors()
        service = null
    }

    /** `bindService` without `BIND_AUTO_CREATE` found nothing to bind to. */
    fun onNoRunningService() {
        isSessionRunning = false
        resetTransientRunningState()
    }

    /** Called by the Activity just before it stops the service: freeze the summary figures. */
    fun onSessionStopping() {
        service?.let { svc ->
            if (svc.sessionStartedAtMs > 0L) lastKnownElapsedMs = System.currentTimeMillis() - svc.sessionStartedAtMs
            lastKnownAboveLineFraction = svc.fractionAboveLine
        }
        stopCollectors()
        service = null
        isSessionRunning = false
        resetTransientRunningState()
        persistSummary()
    }

    private fun resetTransientRunningState() {
        currentSpeakerSlot = null
        quietSlots = emptySet()
        captureHealth = AudioCaptureService.CaptureHealth.OK
        isSpeechDetected = false
        liveElapsedMs = 0L
    }

    /** "New session" from the summary: durations reset, names and tiles persist (§34.4). */
    fun newSession() {
        clearForNewSession()
    }

    private fun clearForNewSession() {
        lastKnownDurations = emptyMap()
        lastKnownTurns = emptyMap()
        lastKnownLoudness = emptyMap()
        lastKnownAboveLineFraction = 0f
        lastKnownLevelDb = LoudnessMeter.SILENCE_DBFS
        lastKnownElapsedMs = 0L
        lastKnownCentroids = emptyMap()
        lastRunMode = null
        quietSlots = emptySet()
        speakerProfileIdsBySlot.clear()
        currentSpeakerSlot = null
        blendedSlots = emptySet()
        persistSummary()
    }

    /**
     * Names and colours from the setup tiles onto the slots the service gave them (§34.4): the
     * enrolled tiles are slots 0 until [enrolledCount] in tile order, remembered profiles follow,
     * and a tile with a name but no recording is assigned to the next slots in tile order -- the
     * same speaking-order heuristic ordinary names have always used, no better and no worse.
     */
    private fun applyEnrolmentNames(enrolledCount: Int, rememberedCount: Int) {
        if (lastRunMode != SessionMode.VOICES) return
        val app = getApplication<Application>()
        val enrolled = enrolledTiles().take(enrolledCount)
        enrolled.forEachIndexed { slot, tile ->
            EnrolmentSession.names[tile]?.let { speakerNames[slot] = it } ?: speakerNames.remove(slot)
            speakerColors[slot] = SpeakerColorPicker.colorForSlot(app, tile)
        }
        var nextSlot = enrolledCount + rememberedCount
        (0 until speakerCount).filter { it !in enrolled && !EnrolmentSession.names[it].isNullOrBlank() }.forEach { tile ->
            speakerNames[nextSlot] = EnrolmentSession.names.getValue(tile)
            speakerColors[nextSlot] = SpeakerColorPicker.colorForSlot(app, tile)
            nextSlot++
        }
    }

    private fun startCollectors(svc: AudioCaptureService) {
        stopCollectors()
        collectors += viewModelScope.launch { svc.isSpeechDetected.collect { isSpeechDetected = it } }
        collectors += viewModelScope.launch { svc.currentSpeakerSlot.collect { currentSpeakerSlot = it } }
        collectors += viewModelScope.launch {
            svc.captureHealth.collect { health ->
                captureHealth = health
                if (health == AudioCaptureService.CaptureHealth.FAILED) events.trySend(MainEvent.StopSession)
            }
        }
        collectors += viewModelScope.launch { svc.turnStats.collect { lastKnownTurns = it } }
        collectors += viewModelScope.launch { svc.loudnessRelativeDb.collect { lastKnownLoudness = it } }
        collectors += viewModelScope.launch { svc.speakerDurationsMs.collect { lastKnownDurations = it } }
        collectors += viewModelScope.launch { svc.blendedSlots.collect { blendedSlots = blendedSlots + it } }
        collectors += viewModelScope.launch { svc.speakerCentroids.collect { lastKnownCentroids = it } }
        if (svc.sessionMode == SessionMode.LEVEL_ONLY) {
            collectors += viewModelScope.launch { svc.levelDb.collect { lastKnownLevelDb = it } }
        }
        // Ticks the big elapsed-time figure once a second from the service's start timestamp, and
        // on the same tick asks which rows have gone quiet (§34.5) -- that hint depends on the
        // clock, not on a segment arriving.
        collectors += viewModelScope.launch {
            while (isActive) {
                val start = svc.sessionStartedAtMs
                if (start > 0L) liveElapsedMs = System.currentTimeMillis() - start
                val quiet = svc.quietSlots()
                if (quiet != quietSlots) quietSlots = quiet
                delay(1_000L)
            }
        }
    }

    private fun stopCollectors() {
        collectors.forEach { it.cancel() }
        collectors.clear()
    }

    // ----- Rename, colour, remember, forget (§11.1, §11.2) --------------------------------------------

    override fun openRename(slot: Int) {
        if (effectiveMode() != SessionMode.VOICES) return
        renameDraft = speakerNames[slot].orEmpty()
        renameSlot = slot
    }

    override fun closeRename() {
        renameSlot = null
        overlay = null
    }

    /** The name as the dialog would save it right now: the field's text, else the display name. */
    override fun renameCurrentDisplayName(): String {
        val slot = renameSlot ?: return ""
        return renameDraft.trim().ifEmpty { null } ?: displayNameFor(slot)
    }

    override fun saveRename() {
        val slot = renameSlot ?: return
        val name = renameDraft.trim()
        if (name.isEmpty()) speakerNames.remove(slot) else speakerNames[slot] = name
        persistNamesAndColors()
        closeRename()
    }

    override fun clearRenameName() {
        val slot = renameSlot ?: return
        speakerNames.remove(slot)
        persistNamesAndColors()
        closeRename()
    }

    override fun openColorPicker() {
        overlay = MainOverlay.ColorPicker
    }

    override fun closeOverlay() {
        overlay = null
    }

    override fun pickColor(color: Int) {
        val slot = renameSlot ?: return
        speakerColors[slot] = color
        // Already remembered -- persist the new colour as the "forever" one right away.
        speakerProfileIdsBySlot[slot]?.let { profileStore.updateColor(it, color) }
        persistNamesAndColors()
        overlay = null
    }

    /** The dialog's remember/forget button: which one it is depends on the slot. */
    override fun rememberOrForgetTapped() {
        val slot = renameSlot ?: return
        overlay = if (speakerProfileIdsBySlot.containsKey(slot)) {
            MainOverlay.Forget(renameCurrentDisplayName())
        } else {
            MainOverlay.Consent(renameCurrentDisplayName())
        }
    }

    /** Only after the consent checkbox (§11.2): save the frozen centroid under the current name. */
    override fun confirmRemember() {
        val slot = renameSlot ?: return
        val embedding = lastKnownCentroids[slot]
        if (embedding == null) {
            // Shouldn't happen -- this button only exists once a slot has produced a row, which
            // requires at least one embedding -- but fail closed rather than save nothing under a
            // name.
            overlay = null
            return
        }
        // Carry over an already-chosen session-only colour so it becomes the "forever" one from
        // the moment of remembering.
        val savedId = profileStore.save(renameCurrentDisplayName(), embedding, preferredColor = speakerColors[slot])
        if (savedId != null) {
            speakerProfileIdsBySlot[slot] = savedId
            rememberedSpeakerCount = profileStore.count
            overlay = null
        } else {
            overlay = MainOverlay.RememberLimit
        }
    }

    override fun confirmForget() {
        val slot = renameSlot ?: return
        val existing = speakerProfileIdsBySlot[slot]
        if (existing != null) profileStore.delete(existing)
        speakerProfileIdsBySlot.remove(slot)
        // Revert the display name and colour too, not just the bookkeeping -- otherwise the card
        // still shows the old name/colour with nothing that looks forgotten. The draft is cleared
        // as well, so the dialog's own Save can't silently re-commit the name just cleared.
        speakerNames.remove(slot)
        speakerColors.remove(slot)
        renameDraft = ""
        rememberedSpeakerCount = profileStore.count
        persistNamesAndColors()
        overlay = null
    }

    override fun requestWipeConfirm() {
        overlay = MainOverlay.WipeConfirm
    }

    override fun wipeRememberedSpeakers() {
        profileStore.wipeAll()
        // Also revert any slot's display name and colour back to the defaults if they came from a
        // now-wiped remembered profile -- otherwise they stay on screen with nothing that looks
        // wiped, which reads as "the wipe didn't work" (real feedback from testing on-device).
        speakerProfileIdsBySlot.keys.toList().forEach { slot ->
            speakerNames.remove(slot)
            speakerColors.remove(slot)
        }
        speakerProfileIdsBySlot.clear()
        rememberedSpeakerCount = profileStore.count
        persistNamesAndColors()
        overlay = null
    }

    override fun refreshRememberedSpeakerCount() {
        rememberedSpeakerCount = profileStore.count
    }

    // ----- Saved state (process death; a rotation never reaches this) ------------------------------

    private fun persistSummary() {
        savedState[STATE_ELAPSED_MS] = lastKnownElapsedMs
        savedState[STATE_DURATION_SLOTS] = lastKnownDurations.keys.toIntArray()
        savedState[STATE_DURATION_VALUES] = lastKnownDurations.values.toLongArray()
        savedState[STATE_TURN_SLOTS] = lastKnownTurns.keys.toIntArray()
        savedState[STATE_TURN_COUNTS] = lastKnownTurns.values.map { it.turns }.toIntArray()
        savedState[STATE_TURN_LONGEST] = lastKnownTurns.values.map { it.longestTurnMs }.toLongArray()
        savedState[STATE_LOUDNESS_SLOTS] = lastKnownLoudness.keys.toIntArray()
        savedState[STATE_LOUDNESS_VALUES] = lastKnownLoudness.values.toFloatArray()
        savedState[STATE_ABOVE_LINE_FRACTION] = lastKnownAboveLineFraction
        savedState[STATE_LAST_RUN_MODE] = lastRunMode?.name
    }

    private fun persistNamesAndColors() {
        savedState[STATE_NAME_SLOTS] = speakerNames.keys.toIntArray()
        savedState[STATE_NAME_VALUES] = speakerNames.keys.map { speakerNames.getValue(it) }.toTypedArray()
        savedState[STATE_COLOR_SLOTS] = speakerColors.keys.toIntArray()
        savedState[STATE_COLOR_VALUES] = speakerColors.keys.map { speakerColors.getValue(it) }.toIntArray()
    }

    private fun restoreDurations(): Map<Int, Long> {
        val slots = savedState.get<IntArray>(STATE_DURATION_SLOTS) ?: return emptyMap()
        val values = savedState.get<LongArray>(STATE_DURATION_VALUES) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private fun restoreTurns(): Map<Int, TurnTracker.Stats> {
        val slots = savedState.get<IntArray>(STATE_TURN_SLOTS) ?: return emptyMap()
        val counts = savedState.get<IntArray>(STATE_TURN_COUNTS) ?: return emptyMap()
        val longest = savedState.get<LongArray>(STATE_TURN_LONGEST) ?: return emptyMap()
        return slots.indices.associate { slots[it] to TurnTracker.Stats(counts[it], longest[it], 0L, 0L, 0L) }
    }

    private fun restoreLoudness(): Map<Int, Float> {
        val slots = savedState.get<IntArray>(STATE_LOUDNESS_SLOTS) ?: return emptyMap()
        val values = savedState.get<FloatArray>(STATE_LOUDNESS_VALUES) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private fun restoreNames(): Map<Int, String> {
        val slots = savedState.get<IntArray>(STATE_NAME_SLOTS) ?: return emptyMap()
        val values = savedState.get<Array<String>>(STATE_NAME_VALUES) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private fun restoreColors(): Map<Int, Int> {
        val slots = savedState.get<IntArray>(STATE_COLOR_SLOTS) ?: return emptyMap()
        val values = savedState.get<IntArray>(STATE_COLOR_VALUES) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    override fun onCleared() {
        stopCollectors()
        enrolmentJob?.cancel()
    }

    companion object {
        // The count chips run from two: one person is not a conversation. The upper bound is the
        // absolute tracking limit, referenced rather than duplicated so the two can't drift.
        const val MIN_SPEAKER_COUNT = 2
        val MAX_SPEAKER_COUNT = OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS

        // DEVELOPMENT_PLAN.md §17: a slot needs at least this much accumulated speech before it's
        // shown as a speaker row at all. Deliberately the *same* value as
        // AudioCaptureService.EVICTABLE_SLOT_DURATION_MS -- see that constant for why.
        val MIN_DISPLAYED_DURATION_MS = AudioCaptureService.EVICTABLE_SLOT_DURATION_MS

        // Parallel to AppSettings.SELECTABLE_AUDIO_SOURCES. Not localised: debug builds only.
        val AUDIO_SOURCE_LABELS = listOf("VOICE_RECOGNITION (default)", "UNPROCESSED", "MIC")

        fun formatDuration(ms: Long): String {
            val totalSeconds = ms / 1000
            val minutes = totalSeconds / 60
            val seconds = totalSeconds % 60
            return "%d:%02d".format(minutes, seconds)
        }

        private const val STATE_SPEAKER_COUNT = "speakerCount"
        private const val STATE_ELAPSED_MS = "lastKnownElapsedMs"
        private const val STATE_DURATION_SLOTS = "lastKnownDurations.slots"
        private const val STATE_DURATION_VALUES = "lastKnownDurations.values"
        private const val STATE_NAME_SLOTS = "speakerNames.slots"
        private const val STATE_NAME_VALUES = "speakerNames.values"
        private const val STATE_COLOR_SLOTS = "speakerColors.slots"
        private const val STATE_COLOR_VALUES = "speakerColors.values"
        private const val STATE_TURN_SLOTS = "lastKnownTurns.slots"
        private const val STATE_TURN_COUNTS = "lastKnownTurns.counts"
        private const val STATE_TURN_LONGEST = "lastKnownTurns.longest"
        private const val STATE_LOUDNESS_SLOTS = "lastKnownLoudness.slots"
        private const val STATE_LOUDNESS_VALUES = "lastKnownLoudness.values"
        private const val STATE_ABOVE_LINE_FRACTION = "lastKnownAboveLineFraction"
        private const val STATE_LAST_RUN_MODE = "lastRunMode"
    }
}
