package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session's figures (DEVELOPMENT_PLAN.md §49): begin, freeze, clear, and what rides across
 * process death through [SavedValues] -- the keys `onSaveInstanceState` used before §46. */
class SessionStateTest {

    private fun populated(saved: SavedValues = MapSavedValues()): SessionState = SessionState(saved).apply {
        lastRunMode = SessionMode.VOICES
        durations = mapOf(0 to 125_000L, 1 to 83_000L, 2 to 1_500L)
        turns = mapOf(0 to TurnTracker.Stats(12, 25_000L, 1L, 2L, 3L))
        loudness = mapOf(1 to 4.2f)
        centroids = mapOf(0 to floatArrayOf(0.1f, 0.2f))
        currentSpeakerSlot = 0
        quietSlots = setOf(2)
        blendedSlots = setOf(1)
        liveElapsedMs = 250_000L
    }

    @Test
    fun freezeKeepsTheFiguresAndAFreshHolderReadsThemBack() {
        val saved = MapSavedValues()
        val state = populated(saved)

        state.freeze(elapsedMs = 250_000L, aboveLineFraction = 0.25f)

        // What only means something while running is gone; the summary stays.
        assertNull(state.currentSpeakerSlot)
        assertEquals(emptySet<Int>(), state.quietSlots)
        assertEquals(0L, state.liveElapsedMs)
        assertEquals(250_000L, state.elapsedMs)
        assertTrue(state.hasSummary())

        val restored = SessionState(saved)
        assertEquals(SessionMode.VOICES, restored.lastRunMode)
        assertEquals(state.durations, restored.durations)
        assertEquals(12, restored.turns.getValue(0).turns)
        assertEquals(25_000L, restored.turns.getValue(0).longestTurnMs)
        assertEquals(mapOf(1 to 4.2f), restored.loudness)
        assertEquals(250_000L, restored.elapsedMs)
        assertEquals(0.25f, restored.aboveLineFraction, 1e-6f)
        // Centroids are embeddings and never leave RAM (§34.4): a fresh holder has none.
        assertTrue(restored.centroids.isEmpty())
    }

    @Test
    fun freezeWithoutFiguresLeavesTheOldOnesAlone() {
        val state = populated().apply { elapsedMs = 9_000L; aboveLineFraction = 0.5f }
        state.freeze(elapsedMs = null, aboveLineFraction = null)
        assertEquals(9_000L, state.elapsedMs)
        assertEquals(0.5f, state.aboveLineFraction, 1e-6f)
    }

    @Test
    fun beginClearsThePreviousSummaryAndNotesTheMode() {
        val saved = MapSavedValues()
        val state = populated(saved).apply { freeze(250_000L, 0f) }

        state.begin(SessionMode.LEVEL_ONLY)

        assertEquals(SessionMode.LEVEL_ONLY, state.lastRunMode)
        assertTrue(state.durations.isEmpty())
        assertTrue(state.turns.isEmpty())
        assertEquals(0L, state.elapsedMs)
        assertTrue(state.blendedSlots.isEmpty())
        assertEquals(SessionMode.LEVEL_ONLY, SessionState(saved).lastRunMode)
        assertTrue(SessionState(saved).durations.isEmpty())
    }

    @Test
    fun aLevelOnlySummaryNeedsOnlyAnElapsedTime() {
        val state = SessionState(MapSavedValues())
        assertFalse(state.hasSummary())
        state.lastRunMode = SessionMode.LEVEL_ONLY
        assertFalse(state.hasSummary())
        state.elapsedMs = 1L
        assertTrue(state.hasSummary())
    }

    @Test
    fun visibleDurationsDropSlotsBelowTheDisplayFloor() {
        val state = populated()
        assertEquals(setOf(0, 1), state.visibleDurations().keys)
        assertEquals(SessionState.MIN_DISPLAYED_DURATION_MS, AudioCaptureService.EVICTABLE_SLOT_DURATION_MS)
    }

    @Test
    fun durationsFormatAsMinutesAndSeconds() {
        assertEquals("0:00", formatDuration(0L))
        assertEquals("0:09", formatDuration(9_999L))
        assertEquals("4:10", formatDuration(250_000L))
        assertEquals("61:01", formatDuration(3_661_000L))
    }
}
