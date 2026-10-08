package com.example.laberampel

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaRecorder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/**
 * [Settings] on SharedPreferences (DEVELOPMENT_PLAN.md §4 "sensitivity/threshold tuning", §49 for
 * the shape). Ordinary app preference data, not audio/features/embeddings -- storing it doesn't
 * touch the privacy guarantee [PrivacyStorageAuditTest] verifies: only mode names, floats and
 * booleans, never anything derived from audio (the "too loud" line is a level in dBFS the person
 * chose by tapping, not a recording).
 *
 * Each value is held as snapshot state and written through on set, so the one instance the
 * ViewModel owns is what the screen observes. Other instances (the service's, the enrolment
 * recorder's) read the preferences fresh at construction, which is what they need.
 *
 * Read once at session start by the service (EXTRA_VAD_MODE/EXTRA_CLUSTERING_THRESHOLD) --
 * changes apply to the *next* session, except the threshold, the group preset, the chime and the
 * line, which the ViewModel also pushes into the running service.
 */
class AppSettings(context: Context) : Settings {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Stored as the library's own name, as it always was, so an existing install reads back
    // unchanged (§51); the type the rest of the app sees is VadSensitivity.
    private var vadState by mutableStateOf(readVadSensitivity())
    override var vadSensitivity: VadSensitivity
        get() = vadState
        set(value) {
            prefs.edit { putString(KEY_VAD_MODE, value.libraryMode.name) }
            vadState = value
        }

    private var thresholdState by mutableFloatStateOf(prefs.getFloat(KEY_CLUSTERING_THRESHOLD, DEFAULT_CLUSTERING_THRESHOLD))
    override var clusteringThreshold: Float
        get() = thresholdState
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            prefs.edit { putFloat(KEY_CLUSTERING_THRESHOLD, clamped) }
            thresholdState = clamped
        }

    /**
     * Group preset (§34.3). Stored separately from the threshold so a knob moved by hand reads as
     * [GroupPreset.CUSTOM] rather than silently as "Adults". When no preset was ever stored (an
     * install from before presets existed) it is inferred from the threshold, so nobody's
     * carefully-tuned 0.75 turns into a preset it does not match.
     */
    private var presetState by mutableStateOf(readPreset())
    override val groupPreset: GroupPreset get() = presetState

    override fun applyGroupPreset(preset: GroupPreset): Float {
        val threshold = preset.thresholdFor(clusteringThreshold)
        prefs.edit { putString(KEY_GROUP_PRESET, preset.name) }
        presetState = preset
        clusteringThreshold = threshold
        return threshold
    }

    override fun applyKnobThreshold(threshold: Float) {
        clusteringThreshold = threshold
        val preset = GroupPreset.matching(threshold)
        prefs.edit { putString(KEY_GROUP_PRESET, preset.name) }
        presetState = preset
    }

    private var sessionModeState by mutableStateOf(readSessionMode())
    override var sessionMode: SessionMode
        get() = sessionModeState
        set(value) {
            prefs.edit { putString(KEY_SESSION_MODE, value.name) }
            sessionModeState = value
        }

    /** "Show loudness" (§34.5), remembered per mode because the defaults differ per mode: off
     * for Voices, on for the two school modes. */
    private val showLoudnessState = mutableStateMapOf<SessionMode, Boolean>().also { map ->
        SessionMode.entries.forEach { map[it] = prefs.getBoolean(KEY_SHOW_LOUDNESS_PREFIX + it.name, it.showsLoudnessByDefault) }
    }
    override fun showLoudness(mode: SessionMode): Boolean = showLoudnessState[mode] ?: mode.showsLoudnessByDefault
    override fun setShowLoudness(mode: SessionMode, show: Boolean) {
        prefs.edit { putBoolean(KEY_SHOW_LOUDNESS_PREFIX + mode.name, show) }
        showLoudnessState[mode] = show
    }

    /** The level-only mode's "too loud" line in dBFS (§34.5), set by tapping "This is too loud"
     * while the room is at that level. Per device: microphones and their gain differ. */
    private var tooLoudLineState by mutableFloatStateOf(prefs.getFloat(KEY_TOO_LOUD_LINE_DB, DEFAULT_TOO_LOUD_LINE_DB))
    override var tooLoudLineDb: Float
        get() = tooLoudLineState
        set(value) {
            val clamped = value.coerceIn(MIN_LINE_DB, MAX_LINE_DB)
            prefs.edit { putFloat(KEY_TOO_LOUD_LINE_DB, clamped) }
            tooLoudLineState = clamped
        }

    private var chimeState by mutableStateOf(prefs.getBoolean(KEY_CHIME_ABOVE_LINE, false))
    override var chimeAboveLine: Boolean
        get() = chimeState
        set(value) {
            prefs.edit { putBoolean(KEY_CHIME_ABOVE_LINE, value) }
            chimeState = value
        }

    private var tableViewState by mutableStateOf(if (prefs.contains(KEY_TABLE_VIEW)) prefs.getBoolean(KEY_TABLE_VIEW, false) else null)
    override val tableViewOverride: Boolean? get() = tableViewState
    override fun setTableView(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_TABLE_VIEW, enabled) }
        tableViewState = enabled
    }

    // Tabletop dimming (§29.4 W3). On by default: the screen is held awake for the whole
    // conversation, so a face-up phone would otherwise sit at full brightness for 45 minutes.
    private var dimState by mutableStateOf(prefs.getBoolean(KEY_DIM_WHILE_RUNNING, true))
    override var dimWhileRunning: Boolean
        get() = dimState
        set(value) {
            prefs.edit { putBoolean(KEY_DIM_WHILE_RUNNING, value) }
            dimState = value
        }

    // §29.4 W1.4: which microphone path the capture uses. Measurement scaffolding, shown only in
    // debug builds, but it has to live in settings rather than a constant because the comparison
    // it exists for is "record the same room three times, once per source" without three builds.
    private var audioSourceState by mutableIntStateOf(prefs.getInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE))
    override var audioSource: Int
        get() = audioSourceState
        set(value) {
            prefs.edit { putInt(KEY_AUDIO_SOURCE, value) }
            audioSourceState = value
        }

    // Debug-build-only battery/thermal logging: opt-in, defaults OFF even in a debug build.
    private var profilingState by mutableStateOf(prefs.getBoolean(KEY_PROFILING_ENABLED, false))
    override var profilingEnabled: Boolean
        get() = profilingState
        set(value) {
            prefs.edit { putBoolean(KEY_PROFILING_ENABLED, value) }
            profilingState = value
        }

    override fun resetToDefaults() {
        prefs.edit { clear() }
        vadState = readVadSensitivity()
        thresholdState = DEFAULT_CLUSTERING_THRESHOLD
        presetState = readPreset()
        sessionModeState = readSessionMode()
        SessionMode.entries.forEach { showLoudnessState[it] = it.showsLoudnessByDefault }
        tooLoudLineState = DEFAULT_TOO_LOUD_LINE_DB
        chimeState = false
        tableViewState = null
        dimState = true
        audioSourceState = DEFAULT_AUDIO_SOURCE
        profilingState = false
    }

    private fun readVadSensitivity(): VadSensitivity = VadSensitivity.fromLibraryName(prefs.getString(KEY_VAD_MODE, null))

    private fun readPreset(): GroupPreset =
        prefs.getString(KEY_GROUP_PRESET, null)?.let { runCatching { GroupPreset.valueOf(it) }.getOrNull() }
            ?: GroupPreset.matching(prefs.getFloat(KEY_CLUSTERING_THRESHOLD, DEFAULT_CLUSTERING_THRESHOLD))

    private fun readSessionMode(): SessionMode =
        runCatching { SessionMode.valueOf(prefs.getString(KEY_SESSION_MODE, null) ?: "") }.getOrDefault(SessionMode.VOICES)

    companion object {
        private const val PREFS_NAME = "laberampel_settings"
        private const val KEY_VAD_MODE = "vad_mode"
        private const val KEY_CLUSTERING_THRESHOLD = "clustering_threshold"
        private const val KEY_GROUP_PRESET = "group_preset"
        private const val KEY_SESSION_MODE = "session_mode"
        private const val KEY_SHOW_LOUDNESS_PREFIX = "show_loudness_"
        private const val KEY_TOO_LOUD_LINE_DB = "too_loud_line_db"
        private const val KEY_CHIME_ABOVE_LINE = "chime_above_line"
        private const val KEY_TABLE_VIEW = "table_view"
        private const val KEY_PROFILING_ENABLED = "profiling_enabled"
        private const val KEY_DIM_WHILE_RUNNING = "dim_while_running"
        private const val KEY_AUDIO_SOURCE = "audio_source"

        // What the app has always used: it typically disables AGC and noise suppression, which
        // is what makes loudness and embeddings comparable across a session.
        val DEFAULT_AUDIO_SOURCE: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION

        // The three worth comparing on a real phone in a real room (§29.4 W1.4): the shipped
        // default, the rawest path the platform offers, and the ordinary one everything else uses.
        val SELECTABLE_AUDIO_SOURCES = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC,
        )

        // Parallel to SELECTABLE_AUDIO_SOURCES. Not localised: this control only ever appears in
        // a debug build, and the names are the platform's own.
        val AUDIO_SOURCE_LABELS = listOf("VOICE_RECOGNITION (default)", "UNPROCESSED", "MIC")

        val DEFAULT_VAD_SENSITIVITY: VadSensitivity = VadSensitivity.NORMAL
        const val DEFAULT_CLUSTERING_THRESHOLD: Float = OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD

        /** §34.5's default for the "too loud" line. A phone on a table in a lively classroom sits
         * around -25 to -15 dBFS on VOICE_RECOGNITION; -18 is a starting point, and the button
         * exists precisely because every room and phone differs. */
        const val DEFAULT_TOO_LOUD_LINE_DB = -18f
        const val MIN_LINE_DB = -60f
        const val MAX_LINE_DB = 0f
    }
}
