package com.example.laberampel

import kotlinx.coroutines.channels.ReceiveChannel

/**
 * What [MainScreen] and [MainDialogs] read and call (DEVELOPMENT_PLAN.md §46.4). [MainViewModel]
 * is the one implementation that runs; the Paparazzi suite and `@Preview`s render the screen
 * through a fixed fake instead, which is why the composables do not take the ViewModel itself --
 * a ViewModel needs an Application, SharedPreferences and the Keystore-backed profile store, none
 * of which layoutlib has.
 *
 * Every property is snapshot state in the real implementation, so reading one inside a
 * composable subscribes it.
 */
interface MainScreenModel {
    // Session
    val isSessionRunning: Boolean
    val isSpeechDetected: Boolean
    val captureHealth: AudioCaptureService.CaptureHealth
    val permissionDenied: Boolean
    val speakerCount: Int
    val lastRunMode: SessionMode?
    val lastKnownDurations: Map<Int, Long>
    val lastKnownTurns: Map<Int, TurnTracker.Stats>
    val lastKnownLoudness: Map<Int, Float>
    val lastKnownLevelDb: Float
    val lastKnownAboveLineFraction: Float
    val lastKnownElapsedMs: Long
    val liveElapsedMs: Long
    val quietSlots: Set<Int>
    val blendedSlots: Set<Int>
    val currentSpeakerSlot: Int?
    val speakerNames: Map<Int, String>
    val speakerProfileIdsBySlot: Map<Int, String>
    val rememberedSpeakerCount: Int
    val enrolment: EnrolmentTilesState
    val classifierAvailable: Boolean

    // Settings, mirrored
    val sessionMode: SessionMode
    val groupPreset: GroupPreset
    val clusteringThreshold: Float
    val vadMode: com.konovalov.vad.silero.config.Mode
    val tooLoudLineDb: Float
    val dimWhileRunning: Boolean
    val chimeAboveLine: Boolean
    val audioSource: Int
    val profilingEnabled: Boolean

    // Dialogs
    var settingsOpen: Boolean
    val renameSlot: Int?
    var renameDraft: String
    val overlay: MainOverlay?
    val snackbars: ReceiveChannel<Int>

    fun effectiveMode(): SessionMode
    fun showingSummary(): Boolean
    fun tableViewFor(isLandscape: Boolean): Boolean
    fun toggleTableView(isLandscape: Boolean)
    fun showLoudness(mode: SessionMode): Boolean
    fun displayNameFor(slot: Int): String
    fun speakerColor(slot: Int): Int

    fun selectMode(mode: SessionMode)
    fun selectSpeakerCount(count: Int)
    fun applyPreset(preset: GroupPreset)
    fun knobTurnedWhileRunning(value: Float)
    fun commitSettings(vadMode: com.konovalov.vad.silero.config.Mode, knobValue: Float)
    fun resetSettings()
    fun updateDimWhileRunning(enabled: Boolean)
    fun setShowLoudness(enabled: Boolean)
    fun updateChimeAboveLine(enabled: Boolean)
    fun updateAudioSource(source: Int)
    fun updateProfilingEnabled(enabled: Boolean)
    fun setTooLoudLineToCurrentLevel()
    fun refreshRememberedSpeakerCount()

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
