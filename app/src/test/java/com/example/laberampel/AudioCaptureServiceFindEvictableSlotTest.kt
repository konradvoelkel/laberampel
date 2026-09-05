package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure-function coverage for [AudioCaptureService.findEvictableSlot] (DEVELOPMENT_PLAN.md: fixing
 * a noise/echo blip permanently occupying a speaker slot). The actual reclaiming happens in
 * [OnlineClusterer] (see [OnlineClustererTest]'s own eviction cases) -- this only covers *which*
 * slot gets picked, in isolation from a real running service.
 */
class AudioCaptureServiceFindEvictableSlotTest {

    @Test
    fun picksTheSlotWithLeastDurationBelowTheThreshold() {
        val durations = mapOf(0 to 5000L, 1 to 500L, 2 to 1800L)
        val slot = AudioCaptureService.findEvictableSlot(
            maxSpeakers = 3,
            durations = durations,
            seededSlots = emptySet(),
            thresholdMs = 2000L,
        )
        assertEquals(1, slot)
    }

    @Test
    fun aSlotWithNoRecordedDurationAtAllCountsAsZero() {
        // A slot that's never appeared in speakerDurationsMs (never got a real segment) is just
        // as evictable as one with a tiny recorded duration -- both mean "nothing real happened
        // here yet."
        val durations = mapOf(0 to 5000L, 1 to 4000L) // slot 2 absent entirely
        val slot = AudioCaptureService.findEvictableSlot(
            maxSpeakers = 3,
            durations = durations,
            seededSlots = emptySet(),
            thresholdMs = 2000L,
        )
        assertEquals(2, slot)
    }

    @Test
    fun returnsNullWhenEveryEligibleSlotHasRealDuration() {
        val durations = mapOf(0 to 5000L, 1 to 3000L, 2 to 2500L)
        val slot = AudioCaptureService.findEvictableSlot(
            maxSpeakers = 3,
            durations = durations,
            seededSlots = emptySet(),
            thresholdMs = 2000L,
        )
        assertNull(slot)
    }

    @Test
    fun neverPicksASeededSlotEvenIfItHasNoDurationYet() {
        // DEVELOPMENT_PLAN.md §11.2: a remembered speaker who simply hasn't spoken yet this
        // session must not be evicted as if they were noise.
        val durations = mapOf(0 to 5000L) // slot 1 (seeded) and slot 2 both have no duration
        val slot = AudioCaptureService.findEvictableSlot(
            maxSpeakers = 3,
            durations = durations,
            seededSlots = setOf(1),
            thresholdMs = 2000L,
        )
        assertEquals(2, slot) // not 1, even though it's equally "empty"
    }

    @Test
    fun returnsNullWhenEveryNonSeededSlotIsProtectedOrAboveThreshold() {
        val durations = mapOf(0 to 5000L) // slot 1 is seeded and has no duration
        val slot = AudioCaptureService.findEvictableSlot(
            maxSpeakers = 2,
            durations = durations,
            seededSlots = setOf(1),
            thresholdMs = 2000L,
        )
        assertNull(slot)
    }
}
