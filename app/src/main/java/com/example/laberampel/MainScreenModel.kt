package com.example.laberampel

import kotlinx.coroutines.channels.ReceiveChannel

/**
 * What [MainScreen] and [MainDialogs] read and call (DEVELOPMENT_PLAN.md §46.4, §49).
 * [MainViewModel] is the one implementation that runs; the Paparazzi suite and the Compose UI
 * tests render the screen through `PreviewMainModel`, a fake with the same shape -- which is why
 * the composables do not take the ViewModel itself.
 *
 * The figures of the session live in [session], the names and colours in [speakers], the
 * preferences in [settings]; all three are snapshot state, so a composable that reads them
 * recomposes when they change.
 */
interface MainScreenModel {
    val session: SessionState
    val speakers: SpeakerIdentities
    val settings: Settings
    val enrolment: EnrolmentTilesState

    val isSessionRunning: Boolean
    val isSpeechDetected: Boolean
    val captureHealth: AudioCaptureService.CaptureHealth
    val permissionDenied: Boolean
    val speakerCount: Int
    val classifierAvailable: Boolean

    // Dialogs
    var settingsOpen: Boolean
    val renameSlot: Int?
    var renameDraft: String
    val overlay: MainOverlay?
    val snackbars: ReceiveChannel<Int>

    /** The mode that governs what is on screen: the running/last session's, else the chosen one. */
    fun effectiveMode(): SessionMode
    fun showingSummary(): Boolean
    fun tableViewFor(isLandscape: Boolean): Boolean
    fun toggleTableView(isLandscape: Boolean)
    fun displayNameFor(slot: Int): String
    fun speakerColor(slot: Int): Int

    fun selectMode(mode: SessionMode)
    fun selectSpeakerCount(count: Int)
    fun applyPreset(preset: GroupPreset)
    fun knobTurnedWhileRunning(value: Float)
    fun commitSettings(vadMode: com.konovalov.vad.silero.config.Mode, knobValue: Float)
    fun resetSettings()
    fun setShowLoudness(enabled: Boolean)
    fun updateChimeAboveLine(enabled: Boolean)
    fun setTooLoudLineToCurrentLevel()

    fun openRename(slot: Int)
    fun closeRename()
    fun renameCurrentDisplayName(): String
    fun saveRename()
    fun clearRenameName()
    fun openColorPicker()
    fun closeOverlay()
    fun pickColor(color: Int)
    fun rememberOrForgetTapped()
    fun confirmRemember()
    fun confirmForget()
    fun requestWipeConfirm()
    fun wipeRememberedSpeakers()
}
