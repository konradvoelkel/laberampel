package com.example.laberampel

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.konovalov.vad.silero.config.Mode
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * A fixed [MainScreenModel] for the Paparazzi suite (DEVELOPMENT_PLAN.md §46.5): the setup screen
 * before any session, three expected speakers, the Adults preset, nothing remembered. Writes are
 * no-ops; what a snapshot needs is a state, not behaviour.
 */
class PreviewMainModel(private val context: Context) : MainScreenModel {
    override val isSessionRunning = false
    override val isSpeechDetected = false
    override val captureHealth = AudioCaptureService.CaptureHealth.OK
    override val permissionDenied = false
    override val speakerCount = AudioCaptureService.DEFAULT_EXPECTED_SPEAKERS
    override val lastRunMode: SessionMode? = null
    override val lastKnownDurations: Map<Int, Long> = emptyMap()
    override val lastKnownTurns: Map<Int, TurnTracker.Stats> = emptyMap()
    override val lastKnownLoudness: Map<Int, Float> = emptyMap()
    override val lastKnownLevelDb = LoudnessMeter.SILENCE_DBFS
    override val lastKnownAboveLineFraction = 0f
    override val lastKnownElapsedMs = 0L
    override val liveElapsedMs = 0L
    override val quietSlots: Set<Int> = emptySet()
    override val blendedSlots: Set<Int> = emptySet()
    override val currentSpeakerSlot: Int? = null
    override val speakerNames: Map<Int, String> = emptyMap()
    override val speakerProfileIdsBySlot: Map<Int, String> = emptyMap()
    override val rememberedSpeakerCount = 0
    override val enrolment = EnrolmentTilesState()
    override val classifierAvailable = true

    override val sessionMode = SessionMode.VOICES
    override val groupPreset = GroupPreset.ADULTS
    override val clusteringThreshold = GroupPreset.ADULTS.threshold!!
    override val vadMode: Mode = Mode.NORMAL
    override val tooLoudLineDb = AppSettings.DEFAULT_TOO_LOUD_LINE_DB
    override val dimWhileRunning = true
    override val chimeAboveLine = false
    override val audioSource = AppSettings.DEFAULT_AUDIO_SOURCE
    override val profilingEnabled = false

    override var settingsOpen by mutableStateOf(false)
    override val renameSlot: Int? = null
    override var renameDraft by mutableStateOf("")
    override val overlay: MainOverlay? = null
    override val snackbars: ReceiveChannel<Int> = Channel()

    override fun effectiveMode(): SessionMode = sessionMode
    override fun showingSummary(): Boolean = false
    override fun tableViewFor(isLandscape: Boolean): Boolean = isLandscape
    override fun toggleTableView(isLandscape: Boolean) = Unit
    override fun showLoudness(mode: SessionMode): Boolean = mode.showsLoudnessByDefault
    override fun displayNameFor(slot: Int): String = context.getString(R.string.speaker_row_format, slot + 1)
    override fun speakerColor(slot: Int): Int = SpeakerColorPicker.colorForSlot(context, slot)

    override fun selectMode(mode: SessionMode) = Unit
    override fun selectSpeakerCount(count: Int) = Unit
    override fun applyPreset(preset: GroupPreset) = Unit
    override fun knobTurnedWhileRunning(value: Float) = Unit
    override fun commitSettings(vadMode: Mode, knobValue: Float) = Unit
    override fun resetSettings() = Unit
    override fun updateDimWhileRunning(enabled: Boolean) = Unit
    override fun setShowLoudness(enabled: Boolean) = Unit
    override fun updateChimeAboveLine(enabled: Boolean) = Unit
    override fun updateAudioSource(source: Int) = Unit
    override fun updateProfilingEnabled(enabled: Boolean) = Unit
    override fun setTooLoudLineToCurrentLevel() = Unit
    override fun refreshRememberedSpeakerCount() = Unit

    override fun openRename(slot: Int) = Unit
    override fun closeRename() = Unit
    override fun renameCurrentDisplayName(): String = ""
    override fun saveRename() = Unit
    override fun clearRenameName() = Unit
    override fun openColorPicker() = Unit
    override fun closeOverlay() = Unit
    override fun pickColor(color: Int) = Unit
    override fun rememberOrForgetTapped() = Unit
    override fun confirmRemember() = Unit
    override fun confirmForget() = Unit
    override fun requestWipeConfirm() = Unit
    override fun wipeRememberedSpeakers() = Unit
}

/** Actions that go nowhere, for snapshots. */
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
