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
 * class only ever stores a mode name and a float, never anything derived from audio).
 *
 * Read once at session start (AudioCaptureService's EXTRA_VAD_MODE/EXTRA_CLUSTERING_THRESHOLD) --
 * changes here apply to the *next* session, not one already running.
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

        // Mode.OFF exists in the library but disables VAD entirely, which isn't a meaningful
        // "sensitivity" choice for this app -- excluded from the settings UI.
        val SELECTABLE_VAD_MODES = listOf(Mode.NORMAL, Mode.AGGRESSIVE, Mode.VERY_AGGRESSIVE)
    }
}
