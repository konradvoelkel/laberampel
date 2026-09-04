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

    fun reset() {
        _speakerDurationsMs.value = emptyMap()
    }
}
