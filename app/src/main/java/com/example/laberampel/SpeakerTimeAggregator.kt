package com.example.laberampel

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory speakerSlot -> total speaking duration (ms), never persisted. Matches the "Agg" box
 * in DEVELOPMENT_PLAN.md §3.3's target architecture diagram.
 */
class SpeakerTimeAggregator {
    private val _speakerDurationsMs = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val speakerDurationsMs: StateFlow<Map<Int, Long>> = _speakerDurationsMs.asStateFlow()

    fun addSegment(speakerSlot: Int, durationMs: Long) {
        val current = _speakerDurationsMs.value
        val existing = current[speakerSlot] ?: 0L
        _speakerDurationsMs.value = current + (speakerSlot to (existing + durationMs))
    }

    /** Clears one slot's accumulated duration back to zero without touching any other slot --
     * used when [OnlineClusterer] reclaims a near-empty slot from a noise/echo blip for a new
     * speaker (DEVELOPMENT_PLAN.md), so the new speaker's total doesn't start inflated by
     * whatever sliver of duration the evicted slot had already accumulated. */
    fun resetSlot(speakerSlot: Int) {
        _speakerDurationsMs.value = _speakerDurationsMs.value - speakerSlot
    }

    fun reset() {
        _speakerDurationsMs.value = emptyMap()
    }
}
