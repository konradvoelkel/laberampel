package com.example.laberampel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The figures of the running session, or of the last one while its summary is shown
 * (DEVELOPMENT_PLAN.md §49; before, fields of the ViewModel). Live values arrive from the
 * service's flows while a session runs; on stop they are frozen and stay as the summary instead
 * of being cleared away (Phase 3), until "New session" or the next start. The summary rides in
 * [SavedValues] so process death keeps it, as `onSaveInstanceState` did before §46.
 */
class SessionState(private val saved: SavedValues) {

    /** The mode of the running session, or of the last one while its summary is shown; null
     * before any session. */
    var lastRunMode: SessionMode? by mutableStateOf(saved.get<String>(KEY_LAST_RUN_MODE)?.let { runCatching { SessionMode.valueOf(it) }.getOrNull() })

    var durations: Map<Int, Long> by mutableStateOf(restoreLongs(KEY_DURATION_SLOTS, KEY_DURATION_VALUES))
    var turns: Map<Int, TurnTracker.Stats> by mutableStateOf(restoreTurns())
    var loudness: Map<Int, Float> by mutableStateOf(restoreFloats(KEY_LOUDNESS_SLOTS, KEY_LOUDNESS_VALUES))
    var levelDb: Float by mutableFloatStateOf(LoudnessMeter.SILENCE_DBFS)
    var aboveLineFraction: Float by mutableFloatStateOf(saved[KEY_ABOVE_LINE_FRACTION] ?: 0f)

    /** The frozen length of the last session (§32). */
    var elapsedMs: Long by mutableLongStateOf(saved[KEY_ELAPSED_MS] ?: 0L)

    /** The live figure, ticking once a second while running. */
    var liveElapsedMs: Long by mutableLongStateOf(0L)

    var quietSlots: Set<Int> by mutableStateOf(emptySet())

    /** Slots the app believes hold more than one person (§30.11). Cleared only by a new session. */
    var blendedSlots: Set<Int> by mutableStateOf(emptySet())
    var currentSpeakerSlot: Int? by mutableStateOf(null)

    /** The last centroids, kept so "remember this speaker" has something to save from the summary. */
    var centroids: Map<Int, FloatArray> = emptyMap()

    fun hasSummary(): Boolean =
        durations.isNotEmpty() || (lastRunMode == SessionMode.LEVEL_ONLY && elapsedMs > 0L)

    /** Slots with enough speech to be shown as a row at all (§17). */
    fun visibleDurations(): Map<Int, Long> = durations.filterValues { it >= MIN_DISPLAYED_DURATION_MS }

    /** A session starts: the previous figures go, the mode is noted. */
    fun begin(mode: SessionMode) {
        clear()
        lastRunMode = mode
        persist()
    }

    /** The session stops: the final length and the share above the line are frozen. */
    fun freeze(elapsedMs: Long?, aboveLineFraction: Float?) {
        elapsedMs?.let { this.elapsedMs = it }
        aboveLineFraction?.let { this.aboveLineFraction = it }
        resetTransient()
        persist()
    }

    /** What only means something while running. */
    fun resetTransient() {
        currentSpeakerSlot = null
        quietSlots = emptySet()
        liveElapsedMs = 0L
    }

    /** "New session" from the summary, or the start of the next one: everything per session goes.
     * Names, colours and the enrolment tiles live elsewhere and persist (§34.4). */
    fun clear() {
        durations = emptyMap()
        turns = emptyMap()
        loudness = emptyMap()
        aboveLineFraction = 0f
        levelDb = LoudnessMeter.SILENCE_DBFS
        elapsedMs = 0L
        centroids = emptyMap()
        lastRunMode = null
        quietSlots = emptySet()
        currentSpeakerSlot = null
        blendedSlots = emptySet()
        persist()
    }

    fun persist() {
        saved[KEY_ELAPSED_MS] = elapsedMs
        saved[KEY_DURATION_SLOTS] = durations.keys.toIntArray()
        saved[KEY_DURATION_VALUES] = durations.keys.map { durations.getValue(it) }.toLongArray()
        saved[KEY_TURN_SLOTS] = turns.keys.toIntArray()
        saved[KEY_TURN_COUNTS] = turns.keys.map { turns.getValue(it).turns }.toIntArray()
        saved[KEY_TURN_LONGEST] = turns.keys.map { turns.getValue(it).longestTurnMs }.toLongArray()
        saved[KEY_LOUDNESS_SLOTS] = loudness.keys.toIntArray()
        saved[KEY_LOUDNESS_VALUES] = loudness.keys.map { loudness.getValue(it) }.toFloatArray()
        saved[KEY_ABOVE_LINE_FRACTION] = aboveLineFraction
        saved[KEY_LAST_RUN_MODE] = lastRunMode?.name
    }

    private fun restoreLongs(slotsKey: String, valuesKey: String): Map<Int, Long> {
        val slots = saved.get<IntArray>(slotsKey) ?: return emptyMap()
        val values = saved.get<LongArray>(valuesKey) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private fun restoreFloats(slotsKey: String, valuesKey: String): Map<Int, Float> {
        val slots = saved.get<IntArray>(slotsKey) ?: return emptyMap()
        val values = saved.get<FloatArray>(valuesKey) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private fun restoreTurns(): Map<Int, TurnTracker.Stats> {
        val slots = saved.get<IntArray>(KEY_TURN_SLOTS) ?: return emptyMap()
        val counts = saved.get<IntArray>(KEY_TURN_COUNTS) ?: return emptyMap()
        val longest = saved.get<LongArray>(KEY_TURN_LONGEST) ?: return emptyMap()
        return slots.indices.associate { slots[it] to TurnTracker.Stats(counts[it], longest[it], 0L, 0L, 0L) }
    }

    companion object {
        // DEVELOPMENT_PLAN.md §17: a slot needs at least this much accumulated speech before it's
        // shown as a speaker row at all. Deliberately the *same* value as
        // AudioCaptureService.EVICTABLE_SLOT_DURATION_MS -- see that constant for why.
        val MIN_DISPLAYED_DURATION_MS = AudioCaptureService.EVICTABLE_SLOT_DURATION_MS

        private const val KEY_ELAPSED_MS = "lastKnownElapsedMs"
        private const val KEY_DURATION_SLOTS = "lastKnownDurations.slots"
        private const val KEY_DURATION_VALUES = "lastKnownDurations.values"
        private const val KEY_TURN_SLOTS = "lastKnownTurns.slots"
        private const val KEY_TURN_COUNTS = "lastKnownTurns.counts"
        private const val KEY_TURN_LONGEST = "lastKnownTurns.longest"
        private const val KEY_LOUDNESS_SLOTS = "lastKnownLoudness.slots"
        private const val KEY_LOUDNESS_VALUES = "lastKnownLoudness.values"
        private const val KEY_ABOVE_LINE_FRACTION = "lastKnownAboveLineFraction"
        private const val KEY_LAST_RUN_MODE = "lastRunMode"
    }
}

/** m:ss, the one format the app shows a duration in. */
fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
