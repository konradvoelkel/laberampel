package com.example.laberampel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.konovalov.vad.silero.config.Mode
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * A [MainScreenModel] with state but no service behind it (DEVELOPMENT_PLAN.md §46.5, §49): the
 * Paparazzi suite puts it into a scenario -- the setup screen, a running list, a summary, the
 * ring, the level meter -- and renders; the Compose UI tests use it where a state is all a case
 * needs. The real figures and identities ([SessionState], [SpeakerIdentities]) sit behind it on
 * fakes, so a scenario sets `session.durations` the way the service would.
 */
class PreviewMainModel(
    strings: Strings,
    override val settings: Settings = FakeSettings(),
    saved: SavedValues = MapSavedValues(),
    profileStore: ProfileStore = FakeProfileStore(),
) : MainScreenModel {
    override val session = SessionState(saved)
    override val speakers = SpeakerIdentities(saved, profileStore, strings)
    override val enrolment = EnrolmentTilesState()

    override var isSessionRunning by mutableStateOf(false)
    override var isSpeechDetected by mutableStateOf(false)
    override var captureHealth by mutableStateOf(AudioCaptureService.CaptureHealth.OK)
    override var permissionDenied by mutableStateOf(false)
    override var speakerCount by mutableIntStateOf(AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS)
    override val classifierAvailable = true

    override var settingsOpen by mutableStateOf(false)
    override var renameSlot: Int? by mutableStateOf(null)
    override var renameDraft by mutableStateOf("")
    override var overlay: MainOverlay? by mutableStateOf(null)
    override val snackbars: ReceiveChannel<Int> = Channel()

    override fun effectiveMode(): SessionMode = session.lastRunMode ?: settings.sessionMode
    override fun showingSummary(): Boolean = !isSessionRunning && session.hasSummary()
    override fun tableViewFor(isLandscape: Boolean): Boolean = settings.tableView(isLandscape)
    override fun toggleTableView(isLandscape: Boolean) = settings.setTableView(!tableViewFor(isLandscape))
    override fun displayNameFor(slot: Int): String = speakers.displayNameFor(slot, effectiveMode())
    override fun speakerColor(slot: Int): Int = speakers.color(slot)

    override fun selectMode(mode: SessionMode) { settings.sessionMode = mode }
    override fun selectSpeakerCount(count: Int) { speakerCount = count }
    override fun applyPreset(preset: GroupPreset) { settings.applyGroupPreset(preset) }
    override fun knobTurnedWhileRunning(value: Float) { if (isSessionRunning) settings.applyKnobThreshold(value) }
    override fun commitSettings(vadMode: Mode, knobValue: Float) { settings.vadMode = vadMode; settings.applyKnobThreshold(knobValue) }
    override fun resetSettings() = settings.resetToDefaults()
    override fun setShowLoudness(enabled: Boolean) = settings.setShowLoudness(effectiveMode(), enabled)
    override fun updateChimeAboveLine(enabled: Boolean) { settings.chimeAboveLine = enabled }
    override fun setTooLoudLineToCurrentLevel() { settings.tooLoudLineDb = session.levelDb }

    override fun openRename(slot: Int) { renameDraft = speakers.names[slot].orEmpty(); renameSlot = slot }
    override fun closeRename() { renameSlot = null; overlay = null }
    override fun renameCurrentDisplayName(): String = renameSlot?.let { renameDraft.trim().ifEmpty { null } ?: displayNameFor(it) }.orEmpty()
    override fun saveRename() { renameSlot?.let { speakers.rename(it, renameDraft) }; closeRename() }
    override fun clearRenameName() { renameSlot?.let { speakers.rename(it, "") }; closeRename() }
    override fun openColorPicker() { overlay = MainOverlay.ColorPicker }
    override fun closeOverlay() { overlay = null }
    override fun pickColor(color: Int) { renameSlot?.let { speakers.pickColor(it, color) }; overlay = null }
    override fun rememberOrForgetTapped() {
        val slot = renameSlot ?: return
        overlay = if (speakers.profileIdsBySlot.containsKey(slot)) MainOverlay.Forget(renameCurrentDisplayName()) else MainOverlay.Consent(renameCurrentDisplayName())
    }
    override fun confirmRemember() {
        val slot = renameSlot ?: return
        val embedding = session.centroids[slot] ?: run { overlay = null; return }
        overlay = if (speakers.remember(slot, renameCurrentDisplayName(), embedding)) null else MainOverlay.RememberLimit
    }
    override fun confirmForget() { renameSlot?.let { speakers.forget(it) }; renameDraft = ""; overlay = null }
    override fun requestWipeConfirm() { overlay = MainOverlay.WipeConfirm }
    override fun wipeRememberedSpeakers() { speakers.wipeAll(); overlay = null }
}

/** Actions that go nowhere, for snapshots and for cases that never leave the screen. */
val noMainScreenActions = MainScreenActions(
    onRecordTapped = {},
    onNewSession = {},
    onForTheRoom = {},
    onRationale = {},
    onOpenWebsite = {},
    onOpenLicenses = {},
    onEnrol = {},
    onAskMicAgain = {},
    onOpenAppSettings = {},
)

/*
 * Scenarios the snapshots and the UI tests share. Three voices; Anna renamed; slot 1 flagged as
 * two people and the loudest, slot 2 quiet for a while; four minutes in.
 */

fun PreviewMainModel.threeVoices() {
    session.lastRunMode = SessionMode.VOICES
    session.durations = mapOf(0 to 125_000L, 1 to 83_000L, 2 to 42_000L)
    session.turns = mapOf(
        0 to TurnTracker.Stats(12, 25_000L, 0L, 0L, 0L),
        1 to TurnTracker.Stats(7, 18_000L, 0L, 0L, 0L),
        2 to TurnTracker.Stats(3, 9_000L, 0L, 0L, 0L),
    )
    session.loudness = mapOf(1 to 4.2f)
    session.blendedSlots = setOf(1)
    session.quietSlots = setOf(2)
    speakers.names[0] = "Anna"
    settings.setShowLoudness(SessionMode.VOICES, true)
}

fun PreviewMainModel.runningList() {
    threeVoices()
    isSessionRunning = true
    session.currentSpeakerSlot = 0
    session.liveElapsedMs = 250_000L
}

fun PreviewMainModel.summary() {
    threeVoices()
    isSessionRunning = false
    session.elapsedMs = 250_000L
}

fun PreviewMainModel.runningRing() {
    runningList()
    settings.setTableView(true)
}

fun PreviewMainModel.runningLevelOnly() {
    isSessionRunning = true
    session.lastRunMode = SessionMode.LEVEL_ONLY
    session.levelDb = -22f
    session.liveElapsedMs = 61_000L
}
