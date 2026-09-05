package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerTimeAggregatorTest {

    @Test
    fun accumulatesDurationPerSpeaker() {
        val aggregator = SpeakerTimeAggregator()
        aggregator.addSegment(0, 1000)
        aggregator.addSegment(1, 500)
        aggregator.addSegment(0, 2000)

        val durations = aggregator.speakerDurationsMs.value
        assertEquals(3000L, durations[0])
        assertEquals(500L, durations[1])
    }

    @Test
    fun resetClearsAllDurations() {
        val aggregator = SpeakerTimeAggregator()
        aggregator.addSegment(0, 1000)
        aggregator.reset()
        assertEquals(emptyMap<Int, Long>(), aggregator.speakerDurationsMs.value)
    }

    @Test
    fun startsEmpty() {
        val aggregator = SpeakerTimeAggregator()
        assertEquals(emptyMap<Int, Long>(), aggregator.speakerDurationsMs.value)
    }

    @Test
    fun resetSlotClearsOnlyThatSlot() {
        // DEVELOPMENT_PLAN.md: when OnlineClusterer reclaims a slot from a noise blip for a new
        // speaker, that slot's tiny existing duration must not carry over into the new speaker's
        // total, but every other slot must be untouched.
        val aggregator = SpeakerTimeAggregator()
        aggregator.addSegment(0, 1000)
        aggregator.addSegment(1, 500)

        aggregator.resetSlot(1)

        val durations = aggregator.speakerDurationsMs.value
        assertEquals(1000L, durations[0])
        assertEquals(null, durations[1])
    }

    @Test
    fun resetSlotOnAnUntouchedSlotIsANoOp() {
        val aggregator = SpeakerTimeAggregator()
        aggregator.addSegment(0, 1000)
        aggregator.resetSlot(5)
        assertEquals(1000L, aggregator.speakerDurationsMs.value[0])
    }
}
