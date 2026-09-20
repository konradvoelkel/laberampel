package com.example.laberampel

import android.content.Context
import android.media.MediaRecorder
import com.konovalov.vad.silero.config.Mode

/**
 * Phase 5 settings (DEVELOPMENT_PLAN.md §4 "sensitivity/threshold tuning"): VAD sensitivity and
 * the clustering similarity threshold, persisted across sessions via SharedPreferences. This is
 * ordinary app preference data, not audio/features/embeddings -- storing it doesn't touch the
 * privacy guarantee that [PrivacyStorageAuditTest][com.example.laberampel.PrivacyStorageAuditTest]
 * verifies (that test's watched directories don't include SharedPreferences' own file, but this
 * class only ever stores mode names, floats and booleans, never anything derived from audio --
 * the "too loud" line is a level in dBFS the person chose by tapping, not a recording).
 *
 * Read once at session start (AudioCaptureService's EXTRA_VAD_MODE/EXTRA_CLUSTERING_THRESHOLD) --
 * changes here apply to the *next* session, not one already running, except the threshold and
 * the group preset, which MainActivity also pushes into the running service.
 */
class AppSettings(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var vadMode: Mode
        get() = runCatching { Mode.valueOf(prefs.getString(KEY_VAD_MODE, null) ?: "") }
            .getOrDefault(DEFAULT_VAD_MODE)
        set(value) = prefs.edit().putString(KEY_VAD_MODE, value.name).apply()

    var clusteringThreshold: Float
        get() = prefs.getFloat(KEY_CLUSTERING_THRESHOLD, DEFAULT_CLUSTERING_THRESHOLD)
        set(value) = prefs.edit().putFloat(KEY_CLUSTERING_THRESHOLD, value.coerceIn(0f, 1f)).apply()

    /**
     * Group preset (DEVELOPMENT_PLAN.md §34.3). Stored separately from the threshold so a knob
     * moved by hand reads as [GroupPreset.CUSTOM] rather than silently as "Adults". When no preset
     * was ever stored (an install from before presets existed) it is inferred from the threshold,
     * so nobody's carefully-tuned 0.75 turns into a preset it does not match.
     */
    var groupPreset: GroupPreset
        get() = prefs.getString(KEY_GROUP_PRESET, null)
            ?.let { runCatching { GroupPreset.valueOf(it) }.getOrNull() }
            ?: GroupPreset.matching(clusteringThreshold)
        set(value) = prefs.edit().putString(KEY_GROUP_PRESET, value.name).apply()

    /** Selects a preset *and* moves the threshold to it in one step -- the only way the two are
     * meant to change together. Returns the threshold now in force. */
    fun applyGroupPreset(preset: GroupPreset): Float {
        val threshold = preset.thresholdFor(clusteringThreshold)
        groupPreset = preset
        clusteringThreshold = threshold
        return threshold
    }

    /** The knob was turned: the threshold is whatever it says and the preset becomes CUSTOM,
     * unless the knob happens to sit exactly on a named preset, which is then named honestly. */
    fun applyKnobThreshold(threshold: Float) {
        clusteringThreshold = threshold
        groupPreset = GroupPreset.matching(threshold)
    }

    /** Session mode (DEVELOPMENT_PLAN.md §34.2). */
    var sessionMode: SessionMode
        get() = runCatching { SessionMode.valueOf(prefs.getString(KEY_SESSION_MODE, null) ?: "") }
            .getOrDefault(SessionMode.VOICES)
        set(value) = prefs.edit().putString(KEY_SESSION_MODE, value.name).apply()

    /** "Show loudness" (§34.5), remembered per mode because the defaults differ per mode: off
     * for Voices, on for the two school modes. */
    fun showLoudness(mode: SessionMode): Boolean =
        prefs.getBoolean(KEY_SHOW_LOUDNESS_PREFIX + mode.name, mode.showsLoudnessByDefault)

    fun setShowLoudness(mode: SessionMode, show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_LOUDNESS_PREFIX + mode.name, show).apply()
    }

    /** The level-only mode's "too loud" line in dBFS (§34.5), set by tapping "This is too loud"
     * while the room is at that level. Per device: microphones and their gain differ. */
    var tooLoudLineDb: Float
        get() = prefs.getFloat(KEY_TOO_LOUD_LINE_DB, DEFAULT_TOO_LOUD_LINE_DB)
        set(value) = prefs.edit().putFloat(KEY_TOO_LOUD_LINE_DB, value.coerceIn(MIN_LINE_DB, MAX_LINE_DB)).apply()

    /** Optional chime when the level crosses the line (§34.5). Off by default. */
    var chimeAboveLine: Boolean
        get() = prefs.getBoolean(KEY_CHIME_ABOVE_LINE, false)
        set(value) = prefs.edit().putBoolean(KEY_CHIME_ABOVE_LINE, value).apply()

    /** Table view (§34.7): the share ring instead of the list. Persisted once toggled; until then
     * landscape -- the tabletop orientation -- defaults to it and portrait to the list. */
    fun tableView(isLandscape: Boolean): Boolean =
        if (prefs.contains(KEY_TABLE_VIEW)) prefs.getBoolean(KEY_TABLE_VIEW, false) else isLandscape

    fun setTableView(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TABLE_VIEW, enabled).apply()
    }

    // Tabletop dimming (DEVELOPMENT_PLAN.md §29.4 W3). On by default: the screen is held awake
    // for the whole conversation, so a face-up phone would otherwise sit at full brightness for
    // 45 minutes. Anyone who dislikes it can turn it off, and any touch undoes it for a while.
    var dimWhileRunning: Boolean
        get() = prefs.getBoolean(KEY_DIM_WHILE_RUNNING, true)
        set(value) = prefs.edit().putBoolean(KEY_DIM_WHILE_RUNNING, value).apply()

    // §29.4 W1.4: which microphone path the capture uses. The product has no reason to expose
    // this -- it is measurement scaffolding, shown only in debug builds (MainActivity gates the
    // control on BuildConfig.DEBUG, exactly as it does the profiler toggle) -- but it has to live
    // in settings rather than a constant, because the comparison it exists for is "record the same
    // room three times, once per source" and that must not need three builds. A device that does
    // not support the chosen source falls back to MIC in AudioCaptureService.
    var audioSource: Int
        get() = prefs.getInt(KEY_AUDIO_SOURCE, DEFAULT_AUDIO_SOURCE)
        set(value) = prefs.edit().putInt(KEY_AUDIO_SOURCE, value).apply()

    // Debug-build-only battery/thermal field-test logging (DEVELOPMENT_PLAN.md): opt-in, defaults
    // OFF even in a debug build, so a log file is only ever written for a session someone
    // deliberately chose to profile, not automatically. BatteryThermalProfiler itself is a no-op
    // stub outside debug builds regardless of this value -- see that class.
    var profilingEnabled: Boolean
        get() = prefs.getBoolean(KEY_PROFILING_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_PROFILING_ENABLED, value).apply()

    fun resetToDefaults() {
        prefs.edit().clear().apply()
    }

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

        val DEFAULT_VAD_MODE: Mode = Mode.NORMAL
        const val DEFAULT_CLUSTERING_THRESHOLD: Float = OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD

        /** §34.5's default for the "too loud" line. A phone on a table in a lively classroom sits
         * around -25 to -15 dBFS on VOICE_RECOGNITION; -18 is a starting point, and the button
         * exists precisely because every room and phone differs. */
        const val DEFAULT_TOO_LOUD_LINE_DB = -18f
        const val MIN_LINE_DB = -60f
        const val MAX_LINE_DB = 0f

        // Mode.OFF exists in the library but disables VAD entirely, which isn't a meaningful
        // "sensitivity" choice for this app -- excluded from the settings UI.
        val SELECTABLE_VAD_MODES = listOf(Mode.NORMAL, Mode.AGGRESSIVE, Mode.VERY_AGGRESSIVE)
    }
}
