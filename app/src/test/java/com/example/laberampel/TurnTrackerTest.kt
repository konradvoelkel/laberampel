package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [TurnTracker] against the definition in DEVELOPMENT_PLAN.md §34.5, to the millisecond. */
class TurnTrackerTest {

    private val tracker = TurnTracker(turnGapMs = 2000L)

    @Test
    fun consecutiveSegmentsOfOneSlotWithinTheGapAreOneTurn() {
        // Segment 1: 0..1500, segment 2: 2000..3500 (gap 500 ms), segment 3: 5400..6000 (gap 1900).
        assertTrue(tracker.addSegment(0, 1500, arrivalMs = 1500))
        assertFalse(tracker.addSegment(0, 1500, arrivalMs = 3500))
        assertFalse(tracker.addSegment(0, 600, arrivalMs = 6000))
        val stats = tracker.snapshot().getValue(0)
        assertEquals(1, stats.turns)
        assertEquals(3600L, stats.longestTurnMs) // sum of the segment durations, not the span
        assertEquals(3600L, stats.currentTurnMs)
    }

    @Test
    fun aGapOfExactlyTheLimitStartsANewTurn() {
        tracker.addSegment(0, 1000, arrivalMs = 1000)
        // Next segment starts at 3000: gap = 3000 - 1000 = 2000, not "less than" 2000.
        assertTrue(tracker.addSegment(0, 1000, arrivalMs = 4000))
        assertEquals(2, tracker.snapshot().getValue(0).turns)
    }

    @Test
    fun aGapJustUnderTheLimitContinuesTheTurn() {
        tracker.addSegment(0, 1000, arrivalMs = 1000)
        // Starts at 2999: gap 1999.
        assertFalse(tracker.addSegment(0, 1000, arrivalMs = 3999))
        assertEquals(1, tracker.snapshot().getValue(0).turns)
    }

    @Test
    fun aSegmentFromAnotherSlotEndsTheTurnEvenInsideTheGap() {
        tracker.addSegment(0, 1000, arrivalMs = 1000)
        tracker.addSegment(1, 300, arrivalMs = 1400) // a backchannel from someone else
        tracker.addSegment(0, 1000, arrivalMs = 2500) // 100 ms after slot 0's previous end
        val stats = tracker.snapshot()
        assertEquals(2, stats.getValue(0).turns)
        assertEquals(1, stats.getValue(1).turns)
        assertEquals(1000L, stats.getValue(0).longestTurnMs)
    }

    @Test
    fun turnsAreCountedWhenTheyStartAndCurrentTurnIsOnlyForTheLastSpeaker() {
        tracker.addSegment(0, 2000, arrivalMs = 2000)
        tracker.addSegment(0, 2000, arrivalMs = 4000)
        tracker.addSegment(1, 500, arrivalMs = 4600)
        val stats = tracker.snapshot()
        assertEquals(4000L, stats.getValue(0).longestTurnMs)
        assertEquals(0L, stats.getValue(0).currentTurnMs)
        assertEquals(500L, stats.getValue(1).currentTurnMs)
    }

    @Test
    fun longestTurnSurvivesLaterShorterTurns() {
        tracker.addSegment(0, 2000, arrivalMs = 2000)
        tracker.addSegment(0, 2000, arrivalMs = 4000)
        tracker.addSegment(1, 500, arrivalMs = 4600)
        tracker.addSegment(0, 700, arrivalMs = 5400)
        val stats = tracker.snapshot().getValue(0)
        assertEquals(2, stats.turns)
        assertEquals(4000L, stats.longestTurnMs)
        assertEquals(700L, stats.currentTurnMs)
    }

    @Test
    fun resetSlotForgetsThatSlotOnly() {
        tracker.addSegment(0, 1000, arrivalMs = 1000)
        tracker.addSegment(1, 1000, arrivalMs = 2100)
        tracker.resetSlot(1)
        val stats = tracker.snapshot()
        assertEquals(setOf(0), stats.keys)
        // The evicted slot's replacement starts a fresh first turn.
        assertTrue(tracker.addSegment(1, 500, arrivalMs = 2700))
        assertEquals(1, tracker.snapshot().getValue(1).turns)
    }

    @Test
    fun quietSlotHintFiresOnlyWhenOthersKeptTalking() {
        val silence = TurnTracker.TURN_SILENCE_HINT_MS
        tracker.addSegment(0, 1000, arrivalMs = 1000)
        tracker.addSegment(1, 1000, arrivalMs = 3000)
        // Nobody spoke for a long time: a break, not a silenced person.
        assertEquals(emptySet<Int>(), tracker.slotsWithoutTurnFor(silence, nowMs = 3000 + silence + 1))

        // Slot 1 keeps talking for the next five-plus minutes; slot 0 does not.
        tracker.addSegment(1, 1000, arrivalMs = 3000 + silence / 2)
        tracker.addSegment(1, 1000, arrivalMs = 3000 + silence)
        val now = 1000 + silence + 1
        assertEquals(setOf(0), tracker.slotsWithoutTurnFor(silence, nowMs = now))
    }

    @Test
    fun quietSlotHintNeedsAtLeastOneTurnAndClearsOnceTheSlotSpeaksAgain() {
        val silence = TurnTracker.TURN_SILENCE_HINT_MS
        tracker.addSegment(0, 1000, arrivalMs = 1000)
        tracker.addSegment(1, 1000, arrivalMs = 3000 + silence)
        assertEquals(setOf(0), tracker.slotsWithoutTurnFor(silence, nowMs = 4000 + silence))
        tracker.addSegment(0, 1000, arrivalMs = 5000 + silence)
        assertEquals(emptySet<Int>(), tracker.slotsWithoutTurnFor(silence, nowMs = 5000 + silence))
        // A slot that has never spoken is not "quiet" in this sense; it is simply not there.
        assertFalse(2 in tracker.slotsWithoutTurnFor(silence, nowMs = 5000 + 2 * silence))
    }
}
