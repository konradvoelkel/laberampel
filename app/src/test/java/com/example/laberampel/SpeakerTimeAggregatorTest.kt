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
}
