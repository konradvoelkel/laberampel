package com.example.laberampel

/**
 * Counts turns per speaker slot from the same segment stream that feeds [SpeakerTimeAggregator]
 * (DEVELOPMENT_PLAN.md §34.5). Seconds say who held the floor; turns say who got it at all, and a
 * table where one person has 40 % of the time in three long monologues looks different from one
 * where they have it in thirty short exchanges. Both are shown.
 *
 * **Definition (§34.5, verbatim in spirit).** A turn is a maximal run of segments assigned to one
 * slot such that consecutive segments of that slot are separated by less than [turnGapMs] -- the
 * gap being this segment's start minus the previous segment's end for the same slot, where start
 * is arrival time minus duration -- and no segment of another slot lies between them. A turn is
 * counted when it starts. So a backchannel ("mhm") from someone else ends a turn, deliberately:
 * the rationale page says so, and the alternative (ignoring short interjections) needs a rule
 * about what is short enough to ignore that nobody at the table could predict.
 *
 * Per slot: [Stats.turns], [Stats.longestTurnMs] (sum of that turn's segment durations, so VAD
 * pauses inside a turn are not counted as speech) and [Stats.currentTurnMs] (the ongoing turn's
 * length while the slot is the last one heard, else 0).
 *
 * Pure Kotlin, no clock of its own: every call takes the time as an argument, which is what makes
 * the definition testable to the millisecond. Synchronised because the capture coroutine writes
 * and the UI thread reads snapshots.
 */
class TurnTracker(private val turnGapMs: Long = TURN_GAP_MS) {

    /** Immutable per-slot snapshot. */
    data class Stats(
        val turns: Int,
        val longestTurnMs: Long,
        val currentTurnMs: Long,
        /** When the slot's most recent segment ended, for the quiet-slot hint. */
        val lastHeardAtMs: Long,
        /** When the slot's most recent turn started. */
        val lastTurnStartedAtMs: Long,
    )

    private class SlotState {
        var turns = 0
        var longestTurnMs = 0L
        var currentTurnMs = 0L
        var lastEndMs = Long.MIN_VALUE
        var lastTurnStartMs = Long.MIN_VALUE
    }

    private val slots = mutableMapOf<Int, SlotState>()
    private var lastSlot: Int? = null

    /**
     * Records one completed segment of [durationMs] for [slot] that arrived (ended) at
     * [arrivalMs]. Returns whether this segment started a new turn.
     */
    @Synchronized
    fun addSegment(slot: Int, durationMs: Long, arrivalMs: Long): Boolean {
        val state = slots.getOrPut(slot) { SlotState() }
        val startMs = arrivalMs - durationMs
        val continues = lastSlot == slot &&
            state.lastEndMs != Long.MIN_VALUE &&
            startMs - state.lastEndMs < turnGapMs
        if (continues) {
            state.currentTurnMs += durationMs
        } else {
            state.turns += 1
            state.currentTurnMs = durationMs
            state.lastTurnStartMs = startMs
        }
        if (state.currentTurnMs > state.longestTurnMs) state.longestTurnMs = state.currentTurnMs
        state.lastEndMs = arrivalMs
        lastSlot = slot
        return !continues
    }

    /** Forgets one slot -- used when the clusterer reclaims a near-empty slot for a new voice
     * (see [SpeakerTimeAggregator.resetSlot]), so the newcomer does not inherit a turn count. */
    @Synchronized
    fun resetSlot(slot: Int) {
        slots.remove(slot)
        if (lastSlot == slot) lastSlot = null
    }

    @Synchronized
    fun reset() {
        slots.clear()
        lastSlot = null
    }

    /** Snapshot of every slot that has had at least one segment. */
    @Synchronized
    fun snapshot(): Map<Int, Stats> = slots.mapValues { (slot, s) ->
        Stats(
            turns = s.turns,
            longestTurnMs = s.longestTurnMs,
            currentTurnMs = if (lastSlot == slot) s.currentTurnMs else 0L,
            lastHeardAtMs = s.lastEndMs,
            lastTurnStartedAtMs = s.lastTurnStartMs,
        )
    }

    /**
     * The "hasn't had a turn in a while" hint (§34.5): slots with at least one turn whose last
     * segment ended at least [silenceMs] before [nowMs], while at least one *other* slot started a
     * turn inside that window. Someone who has been quiet while everyone was quiet (a break) is
     * not flagged; someone who has been quiet while the others kept talking is.
     */
    @Synchronized
    fun slotsWithoutTurnFor(silenceMs: Long, nowMs: Long): Set<Int> {
        val windowStartMs = nowMs - silenceMs
        val latestTurnStart = slots.mapValues { it.value.lastTurnStartMs }
        return slots.filter { (slot, s) ->
            s.turns >= 1 &&
                nowMs - s.lastEndMs >= silenceMs &&
                latestTurnStart.any { (other, start) -> other != slot && start >= windowStartMs }
        }.keys
    }

    companion object {
        /** Two segments of the same slot closer than this belong to one turn (§34.5). */
        const val TURN_GAP_MS = 2000L

        /** How long a slot must go without a turn, while others have them, before the advisory
         * hint is shown (§34.5). Five minutes: shorter fires during any ordinary listening stretch. */
        const val TURN_SILENCE_HINT_MS = 300_000L
    }
}
