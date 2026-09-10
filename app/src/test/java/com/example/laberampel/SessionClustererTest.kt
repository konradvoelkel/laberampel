package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * DEVELOPMENT_PLAN.md §29.4 W2. The behaviours worth pinning down are the ones that make periodic
 * re-clustering safe to put in front of a person: it must actually separate voices, it must not
 * renumber speakers between refreshes, and it must not grow memory without bound.
 */
class SessionClustererTest {

    /** A deterministic, well-separated "voice": a fixed random direction plus small jitter. */
    private fun voice(seed: Int, jitter: Float = 0.08f, dim: Int = 16): () -> FloatArray {
        val random = Random(seed)
        val base = FloatArray(dim) { random.nextFloat() - 0.5f }
        val norm = sqrt(base.sumOf { (it * it).toDouble() }).toFloat()
        for (i in base.indices) base[i] /= norm
        val noise = Random(seed * 31 + 7)
        return { FloatArray(dim) { base[it] + (noise.nextFloat() - 0.5f) * jitter } }
    }

    @Test
    fun reclusteringSeparatesTwoVoicesTheIncrementalPassHadMerged() {
        // The whole point: the incremental clusterer is told everything is slot 0 (as it would be
        // if it had merged the two voices), and re-clustering has to pull them apart anyway.
        val clusterer = SessionClusterer(expectedSpeakers = 2)
        val alice = voice(1)
        val bob = voice(2)
        repeat(20) {
            clusterer.add(alice(), 1000L, onlineSlot = 0)
            clusterer.add(bob(), 1000L, onlineSlot = 0)
        }

        val totals = clusterer.recluster(rechooseK = true)

        assertEquals("expected exactly the two voices present", 2, totals.size)
        val shares = totals.values.map { it.toDouble() / totals.values.sum() }
        assertTrue("expected a roughly even split, got $shares", shares.all { it in 0.35..0.65 })
    }

    @Test
    fun slotIdentitiesSurviveARefresh() {
        // A person keeps the slot the incremental clusterer gave them -- and therefore their name
        // and colour in the UI -- even though every assignment was just recomputed.
        val clusterer = SessionClusterer(expectedSpeakers = 2)
        val alice = voice(3)
        val bob = voice(4)
        repeat(15) {
            clusterer.add(alice(), 1000L, onlineSlot = 0)
            clusterer.add(bob(), 1000L, onlineSlot = 1)
        }
        val first = clusterer.recluster(rechooseK = true)

        repeat(10) { clusterer.add(alice(), 1000L, onlineSlot = 0) }
        val second = clusterer.recluster(rechooseK = false)

        val aliceSlot = first.maxByOrNull { it.value }!!.key
        assertTrue("every slot from the first pass should still exist", first.keys.all { it in second.keys })
        assertTrue(
            "the slot that grew should be the one that kept talking",
            second.getValue(aliceSlot) > first.getValue(aliceSlot),
        )
    }

    @Test
    fun aThirdVoiceGetsItsOwnSlotRatherThanInheritingAnExistingOne() {
        val clusterer = SessionClusterer(expectedSpeakers = 2)
        val alice = voice(5)
        val bob = voice(6)
        repeat(15) {
            clusterer.add(alice(), 1000L, onlineSlot = 0)
            clusterer.add(bob(), 1000L, onlineSlot = 1)
        }
        clusterer.recluster(rechooseK = true)

        val carol = voice(7)
        // The incremental pass folded Carol into Bob's slot; re-clustering must separate her.
        repeat(15) { clusterer.add(carol(), 1000L, onlineSlot = 1) }
        val totals = clusterer.recluster(rechooseK = true)

        assertTrue(
            "expected the third voice to be found despite an estimate of 2, got ${totals.size} slots",
            totals.size >= 3,
        )
    }

    @Test
    fun totalsStayCompleteOnceTheSegmentBufferIsFull() {
        // Past the cap, embeddings stop being retained -- but their time must still be counted, or
        // a long session would silently under-report everyone.
        val clusterer = SessionClusterer(expectedSpeakers = 2, maxSegments = 20)
        val alice = voice(8)
        repeat(50) { clusterer.add(alice(), 1000L, onlineSlot = 0) }
        clusterer.recluster(rechooseK = true)

        val totals = clusterer.recluster(rechooseK = false)
        assertEquals("buffer must stop growing at the cap", 20, clusterer.bufferedSegments)
        assertEquals("every segment's duration must still be counted", 50_000L, totals.values.sum())
    }

    @Test
    fun aTinyBufferIsLeftAloneRatherThanClusteredIntoNoise() {
        val clusterer = SessionClusterer(expectedSpeakers = 3)
        val alice = voice(9)
        repeat(3) { clusterer.add(alice(), 1000L, onlineSlot = 0) }

        val totals = clusterer.recluster(rechooseK = true)

        assertEquals(3000L, totals.values.sum())
        assertTrue("should not invent speakers from 3 segments", totals.size <= 1)
    }
    /**
     * [SessionClusterer.blendedSlots] groups the buffer by the slot `OnlineClusterer` assigned and
     * asks [BlendedSlotDetector] about each one (DEVELOPMENT_PLAN.md §30.11). What this defends is
     * the plumbing -- that a slot holding two voices is reported and a slot holding one is not,
     * and that the answer is per slot rather than per session.
     */
    @Test
    fun blendedSlotsReportsOnlyTheSlotHoldingTwoVoices() {
        val clusterer = SessionClusterer(expectedSpeakers = 2)
        // Slot 0: one voice. Slot 1: two clearly different voices folded together, which is the
        // situation the owner hit with their ten-year-olds.
        repeat(12) { clusterer.add(vectorAt(0.0, it), 1_000L, 0) }
        repeat(6) { clusterer.add(vectorAt(1.0, it), 1_000L, 1) }
        repeat(6) { clusterer.add(vectorAt(2.2, it), 1_000L, 1) }

        assertEquals(setOf(1), clusterer.blendedSlots())
    }

    @Test
    fun blendedSlotsIsEmptyBeforeThereIsEnoughToJudge() {
        val clusterer = SessionClusterer(expectedSpeakers = 2)
        repeat(4) { clusterer.add(vectorAt(0.0, it), 1_000L, 0) }
        repeat(4) { clusterer.add(vectorAt(2.0, it), 1_000L, 0) }

        assertTrue("a handful of segments must not be enough to accuse anyone", clusterer.blendedSlots().isEmpty())
    }

    /** A unit vector `index`-jittered around `angle`, so "same voice" and "different voice" are one
     * parameter apart and a failure says which. */
    private fun vectorAt(angle: Double, index: Int): FloatArray {
        val jittered = angle + (index % 5 - 2) * 0.02
        return FloatArray(16) { d ->
            when (d) {
                0 -> kotlin.math.cos(jittered).toFloat()
                1 -> kotlin.math.sin(jittered).toFloat()
                else -> 0f
            }
        }
    }

}
