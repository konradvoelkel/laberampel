package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * [BlendedSlotDetector] decides whether one speaker row is holding two people
 * (DEVELOPMENT_PLAN.md §30.11). Its bar was set from real data
 * (`research/results/blend_detection.md`: 79 % of genuinely-merged pairs caught, 1 % false
 * alarms); these tests defend the *shape* of the thing on synthetic data where the right answer is
 * known by construction -- one tight group versus two separated groups -- plus the guards that
 * stop it inventing structure in material too thin to judge.
 *
 * Vectors are built on a circle rather than at random, so "two voices" and "one voice with
 * scatter" are controlled by a single angle and a test failure says which property broke.
 */
class BlendedSlotDetectorTest {

    @Test
    fun oneTightGroupIsNotFlagged() {
        val embeddings = cluster(count = 20, centerAngle = 0.0, spread = 0.15, seed = 1)

        val score = BlendedSlotDetector.score(embeddings)

        assertNotNull("20 segments is enough material to judge", score)
        assertTrue("a single voice must score near zero, got $score", score!! < BlendedSlotDetector.BLEND_SCORE_BAR)
        assertFalse(BlendedSlotDetector.isBlended(embeddings))
    }

    @Test
    fun twoSeparatedGroupsAreFlagged() {
        val embeddings =
            cluster(count = 10, centerAngle = 0.0, spread = 0.12, seed = 2) +
                cluster(count = 10, centerAngle = 1.0, spread = 0.12, seed = 3)

        val score = BlendedSlotDetector.score(embeddings)

        assertNotNull(score)
        assertTrue("two distinct voices must score above the bar, got $score", BlendedSlotDetector.isBlended(embeddings))
    }

    @Test
    fun aSlotWithTooFewSegmentsIsNotJudgedAtAll() {
        // Deliberately two obviously-different groups: the point is that the detector refuses to
        // answer rather than that it answers wrongly. Flagging someone's row 20 seconds into a
        // session, on four segments, would be worse than staying quiet.
        val embeddings =
            cluster(count = 3, centerAngle = 0.0, spread = 0.05, seed = 4) +
                cluster(count = 3, centerAngle = 1.2, spread = 0.05, seed = 5)

        assertNull(BlendedSlotDetector.score(embeddings))
        assertFalse(BlendedSlotDetector.isBlended(embeddings))
    }

    @Test
    fun aSliverOnOneSideIsNotAPersonAndIsNotJudged() {
        // 19 segments of one voice and one stray segment: a cough, an echo, someone's chair. The
        // split exists but one side is not a share of the conversation, so there is nothing to say.
        val embeddings =
            cluster(count = 19, centerAngle = 0.0, spread = 0.1, seed = 6) +
                cluster(count = 1, centerAngle = 1.5, spread = 0.0, seed = 7)

        assertNull(BlendedSlotDetector.score(embeddings))
    }

    @Test
    fun theScoreGrowsWithHowDifferentTheTwoVoicesAre() {
        val scores = listOf(0.1, 0.4, 0.8, 1.2).map { separation ->
            BlendedSlotDetector.score(
                cluster(count = 10, centerAngle = 0.0, spread = 0.08, seed = 8) +
                    cluster(count = 10, centerAngle = separation, spread = 0.08, seed = 9),
            )!!
        }

        assertEquals("every case must be judgeable", 4, scores.size)
        assertTrue("score must rise with separation, got $scores", scores.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun theOrderSegmentsArrivedInDoesNotChangeTheAnswer() {
        // Two refreshes of the same session, or the same room on two devices, must not disagree
        // about whether a row is flagged -- which is why the split is seeded deterministically
        // rather than randomly. Compared with a tolerance rather than exactly: summing the same
        // floats in a different order differs in the last bit or two (measured: 0.3727886 vs
        // 0.37278873), which is arithmetic, not disagreement. The decision itself must match
        // exactly, and that is asserted first.
        val embeddings =
            cluster(count = 12, centerAngle = 0.0, spread = 0.1, seed = 10) +
                cluster(count = 12, centerAngle = 0.9, spread = 0.1, seed = 11)
        val shuffled = embeddings.shuffled(Random(12))

        assertEquals(BlendedSlotDetector.isBlended(embeddings), BlendedSlotDetector.isBlended(shuffled))
        assertEquals(BlendedSlotDetector.score(embeddings)!!, BlendedSlotDetector.score(shuffled)!!, 1e-5f)
    }

    /** `count` unit vectors scattered by `spread` radians around `centerAngle`, in a 16-d space. */
    private fun cluster(count: Int, centerAngle: Double, spread: Double, seed: Int): List<FloatArray> {
        val random = Random(seed)
        return List(count) {
            val angle = centerAngle + (random.nextDouble() - 0.5) * 2 * spread
            FloatArray(16) { d ->
                when (d) {
                    0 -> cos(angle).toFloat()
                    1 -> sin(angle).toFloat()
                    else -> (random.nextDouble() - 0.5).toFloat() * 0.02f
                }
            }
        }
    }
}
