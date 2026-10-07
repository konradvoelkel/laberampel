package com.example.laberampel

import android.annotation.SuppressLint
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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

    /** The pre-§50 store could not be carried over; the remembered voices are gone. */
    data object StoragePurged : MainOverlay
}

/**
 * The coordinator behind [MainScreen] (DEVELOPMENT_PLAN.md §46.4, §49): the session's lifecycle
 * as the screen sees it, the dialogs, and the collectors over [AudioCaptureService]'s flows,
 * which write into [session]. The figures live in [SessionState], who the slots are in
 * [SpeakerIdentities], the preferences in [Settings]; all injected, with [Strings] for the words,
 * so the whole thing is a plain JVM subject in `MainViewModelTest` and nothing here touches an
 * Android class but the service it is handed. Survives a rotation by being a ViewModel.
 *
 * The Activity owns what needs an Activity: binding, permissions, window flags, Intents. It hands
 * the bound service in through [onServiceConnected] and takes it away in [detachService].
 */
class MainViewModel(
    saved: SavedValues,
    override val settings: Settings,
    private val profileStore: ProfileStore,
    private val strings: Strings,
    private val recorder: EnrolmentRecording,
    override val classifierAvailable: Boolean,
) : ViewModel(), MainScreenModel {

    override val session = SessionState(saved)
    override val speakers = SpeakerIdentities(saved, profileStore, strings)
    override val enrolment = EnrolmentTilesState()

    override var isSessionRunning by mutableStateOf(false)
        private set
    override var isSpeechDetected by mutableStateOf(false)
        private set
    override var captureHealth by mutableStateOf(AudioCaptureService.CaptureHealth.OK)
        private set

    /** The microphone was refused (§40): the status line says so until a session starts. */
    override var permissionDenied by mutableStateOf(false)
        private set

    override var speakerCount by mutableIntStateOf(saved[KEY_SPEAKER_COUNT] ?: AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS)
        private set
    private val savedValues = saved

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
        // The one-off clean-ups, each said out loud because these profiles exist only because
        // someone consented to them: the §50 move off Jetpack Security leaves nothing readable
        // behind, and the 2026-09-09 embedding-model change (§30.9) left profiles the new model
        // cannot compare against. The storage one wins the dialog -- after it there is nothing
        // left for the model one to count.
        val legacyStore = profileStore.purgeLegacyStorage()
        profileStore.sweepExpired()
        val purged = profileStore.purgeForeignModel()
        overlay = when {
            legacyStore -> MainOverlay.StoragePurged
            purged > 0 -> MainOverlay.ProfilesPurged(purged)
            else -> null
        }
        speakers.refreshRememberedCount()
        if (settings.sessionMode == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) settings.sessionMode = SessionMode.VOICES
    }

    // ----- Derived ----------------------------------------------------------------------------------

    override fun effectiveMode(): SessionMode = session.lastRunMode ?: settings.sessionMode

    override fun showingSummary(): Boolean = !isSessionRunning && session.hasSummary()

    override fun tableViewFor(isLandscape: Boolean): Boolean = settings.tableView(isLandscape)

    override fun toggleTableView(isLandscape: Boolean) {
        settings.setTableView(!tableViewFor(isLandscape))
    }

    override fun displayNameFor(slot: Int): String = speakers.displayNameFor(slot, effectiveMode())

    override fun speakerColor(slot: Int): Int = speakers.color(slot)

    /** The status line's third input besides speech and health (§40). Cleared when a session starts. */
    fun micDenied(canAskAgain: Boolean) {
        permissionDenied = true
        overlay = MainOverlay.MicDenied(canAskAgain)
    }

    fun showSnackbar(messageRes: Int) {
        snackbars.trySend(messageRes)
    }

    // ----- Setup screen and settings ------------------------------------------------------------------

    override fun selectMode(mode: SessionMode) {
        settings.sessionMode = if (mode == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) SessionMode.VOICES else mode
    }

    override fun selectSpeakerCount(count: Int) {
        if (isSessionRunning) return
        speakerCount = count
        savedValues[KEY_SPEAKER_COUNT] = count
    }

    /** Selecting a preset sets the knob (§34.3) and, like the knob, applies live to a running
     * session through the service. */
    override fun applyPreset(preset: GroupPreset) {
        val threshold = settings.applyGroupPreset(preset)
        service?.updateClusteringThreshold(threshold)
    }

    /** The knob while a session runs: live, not gated behind Save (§19). */
    override fun knobTurnedWhileRunning(value: Float) {
        if (!isSessionRunning) return
        settings.applyKnobThreshold(value)
        service?.updateClusteringThreshold(value)
    }

    /** The dialog's Save: VAD mode (next session) and the knob's value (§19). */
    override fun commitSettings(vadSensitivity: VadSensitivity, knobValue: Float) {
        settings.vadSensitivity = vadSensitivity
        settings.applyKnobThreshold(knobValue)
    }

    override fun resetSettings() {
        settings.resetToDefaults()
        if (settings.sessionMode == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) settings.sessionMode = SessionMode.VOICES
    }

    override fun setShowLoudness(enabled: Boolean) {
        settings.setShowLoudness(effectiveMode(), enabled)
    }

    override fun updateChimeAboveLine(enabled: Boolean) {
        settings.chimeAboveLine = enabled
        service?.updateChimeAboveLine(enabled)
    }

    /** "This is too loud" (§34.5): the line becomes the room's level right now, for this device. */
    override fun setTooLoudLineToCurrentLevel() {
        val db = session.levelDb.coerceIn(AppSettings.MIN_LINE_DB, AppSettings.MAX_LINE_DB)
        settings.tooLoudLineDb = db
        service?.updateTooLoudLine(db)
        showSnackbar(R.string.level_too_loud_set)
    }

    // ----- Enrolment (§34.4) --------------------------------------------------------------------------

    /** Tiles with a recorded seed, in tile order, within the current count. */
    private fun enrolledTiles(): List<Int> = EnrolmentSession.seeds.keys.filter { it < speakerCount }.sorted()

    /** Records one tile's seed. The Activity has checked the microphone permission already. */
    fun startEnrolment(tile: Int) {
        if (isSessionRunning || enrolmentJob != null) return
        enrolment.setRecording(tile)
        enrolmentJob = viewModelScope.launch {
            var result: EnrolmentRecorder.Result? = null
            try {
                var lastShownMs = -1L
                result = recorder.record { speechMs ->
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
                enrolment.showStatus(tile, strings.get(R.string.enrolment_done))
            } else {
                enrolment.showStatus(tile, strings.get(R.string.enrolment_failed))
            }
            enrolment.refreshEnrolled()
        }
    }

    fun enrolmentPermissionMissing(tile: Int) {
        enrolment.showStatus(tile, strings.get(R.string.enrolment_permission_needed))
    }

    /** A recording in progress on a tile would hold the microphone the session needs. */
    fun cancelEnrolment() {
        enrolmentJob?.cancel()
    }

    // ----- Session lifecycle, driven by the Activity ------------------------------------------------

    /** What the next session starts with; also the moment the previous summary goes. */
    fun buildSessionStart(): SessionStart {
        val mode = settings.sessionMode.let { if (it == SessionMode.ADULTS_VS_CHILDREN && !classifierAvailable) SessionMode.VOICES else it }
        permissionDenied = false
        speakers.clearProfileIds()
        session.begin(mode)
        val seeds = if (mode == SessionMode.VOICES) enrolledTiles().map { EnrolmentSession.seeds.getValue(it) } else emptyList()
        return SessionStart(
            expectedSpeakers = speakerCount,
            vadSensitivity = settings.vadSensitivity,
            clusteringThreshold = settings.clusteringThreshold,
            mode = mode,
            tooLoudLineDb = settings.tooLoudLineDb,
            chimeAboveLine = settings.chimeAboveLine,
            enrolmentSeeds = seeds,
        )
    }

    fun onServiceConnected(svc: AudioCaptureService) {
        service = svc
        isSessionRunning = true
        permissionDenied = false
        session.lastRunMode = svc.sessionMode
        session.persist()
        speakers.seedFromService(svc.seededProfileIds, svc.seededProfiles)
        if (svc.sessionMode == SessionMode.VOICES) {
            speakers.applyEnrolmentNames(
                tileNames = EnrolmentSession.names.toMap(),
                enrolledTiles = enrolledTiles(),
                enrolledCount = svc.enrolledSlotCount,
                rememberedCount = svc.seededProfiles.size,
                speakerCount = speakerCount,
            )
        }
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
        session.resetTransient()
        captureHealth = AudioCaptureService.CaptureHealth.OK
        isSpeechDetected = false
    }

    /** Called by the Activity just before it stops the service: freeze the summary figures. */
    fun onSessionStopping() {
        val svc = service
        session.freeze(
            elapsedMs = svc?.takeIf { it.sessionStartedAtMs > 0L }?.let { System.currentTimeMillis() - it.sessionStartedAtMs },
            aboveLineFraction = svc?.fractionAboveLine,
        )
        stopCollectors()
        service = null
        isSessionRunning = false
        captureHealth = AudioCaptureService.CaptureHealth.OK
        isSpeechDetected = false
    }

    /** "New session" from the summary: durations reset, names and tiles persist (§34.4). */
    fun newSession() {
        speakers.clearProfileIds()
        session.clear()
    }

    private fun startCollectors(svc: AudioCaptureService) {
        stopCollectors()
        collectors += viewModelScope.launch { svc.isSpeechDetected.collect { isSpeechDetected = it } }
        collectors += viewModelScope.launch { svc.currentSpeakerSlot.collect { session.currentSpeakerSlot = it } }
        collectors += viewModelScope.launch {
            svc.captureHealth.collect { health ->
                captureHealth = health
                if (health == AudioCaptureService.CaptureHealth.FAILED) events.trySend(MainEvent.StopSession)
            }
        }
        collectors += viewModelScope.launch { svc.turnStats.collect { session.turns = it } }
        collectors += viewModelScope.launch { svc.loudnessRelativeDb.collect { session.loudness = it } }
        collectors += viewModelScope.launch { svc.speakerDurationsMs.collect { session.durations = it } }
        collectors += viewModelScope.launch { svc.blendedSlots.collect { session.blendedSlots = session.blendedSlots + it } }
        collectors += viewModelScope.launch { svc.speakerCentroids.collect { session.centroids = it } }
        if (svc.sessionMode == SessionMode.LEVEL_ONLY) {
            collectors += viewModelScope.launch { svc.levelDb.collect { session.levelDb = it } }
        }
        // Ticks the big elapsed-time figure once a second from the service's start timestamp, and
        // on the same tick asks which rows have gone quiet (§34.5) -- that hint depends on the
        // clock, not on a segment arriving.
        collectors += viewModelScope.launch {
            while (isActive) {
                val start = svc.sessionStartedAtMs
                if (start > 0L) session.liveElapsedMs = System.currentTimeMillis() - start
                val quiet = svc.quietSlots()
                if (quiet != session.quietSlots) session.quietSlots = quiet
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
        renameDraft = speakers.names[slot].orEmpty()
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
        speakers.rename(slot, renameDraft)
        closeRename()
    }

    override fun clearRenameName() {
        val slot = renameSlot ?: return
        speakers.rename(slot, "")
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
        speakers.pickColor(slot, color)
        overlay = null
    }

    /** The dialog's remember/forget button: which one it is depends on the slot. */
    override fun rememberOrForgetTapped() {
        val slot = renameSlot ?: return
        overlay = if (speakers.profileIdsBySlot.containsKey(slot)) {
            MainOverlay.Forget(renameCurrentDisplayName())
        } else {
            MainOverlay.Consent(renameCurrentDisplayName())
        }
    }

    /** Only after the consent checkbox (§11.2): save the frozen centroid under the current name. */
    override fun confirmRemember() {
        val slot = renameSlot ?: return
        val embedding = session.centroids[slot]
        if (embedding == null) {
            // Shouldn't happen -- this button only exists once a slot has produced a row, which
            // requires at least one embedding -- but fail closed rather than save nothing under a
            // name.
            overlay = null
            return
        }
        overlay = if (speakers.remember(slot, renameCurrentDisplayName(), embedding)) null else MainOverlay.RememberLimit
    }

    override fun confirmForget() {
        val slot = renameSlot ?: return
        speakers.forget(slot)
        // The draft too, so the dialog's own Save can't silently re-commit the name just cleared.
        renameDraft = ""
        overlay = null
    }

    override fun requestWipeConfirm() {
        overlay = MainOverlay.WipeConfirm
    }

    override fun wipeRememberedSpeakers() {
        speakers.wipeAll()
        overlay = null
    }

    override fun onCleared() {
        stopCollectors()
        enrolmentJob?.cancel()
    }

    companion object {
        private const val KEY_SPEAKER_COUNT = "speakerCount"

        /** The real stack, for `by viewModels { MainViewModel.factory(application) }`. */
        fun factory(app: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                MainViewModel(
                    saved = HandleSavedValues(createSavedStateHandle()),
                    settings = AppSettings(app),
                    profileStore = SpeakerProfileStore(app),
                    strings = AndroidStrings(app),
                    recorder = EnrolmentRecorder(app),
                    classifierAvailable = AdultChildClassifier.isAvailable(app),
                )
            }
        }
    }
}
