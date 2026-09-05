package com.example.laberampel

import android.content.Context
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

        val DEFAULT_VAD_MODE: Mode = Mode.NORMAL
        const val DEFAULT_CLUSTERING_THRESHOLD: Float = OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD

        // Mode.OFF exists in the library but disables VAD entirely, which isn't a meaningful
        // "sensitivity" choice for this app -- excluded from the settings UI.
        val SELECTABLE_VAD_MODES = listOf(Mode.NORMAL, Mode.AGGRESSIVE, Mode.VERY_AGGRESSIVE)
    }
}
