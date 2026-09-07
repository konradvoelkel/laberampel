package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors research/tests/test_clustering.py's OnlineClusterer cases (excluding the merge-pass
 * tests -- merge_similar_clusters was deliberately not ported, see DEVELOPMENT_PLAN.md §4). */
class OnlineClustererTest {

    @Test
    fun firstSegmentCreatesClusterZero() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.9f)
        val idx = clusterer.assign(floatArrayOf(1f, 0f, 0f))
        assertEquals(0, idx)
        assertEquals(1, clusterer.numSpeakersFound)
    }

    @Test
    fun similarVectorReusesExistingCluster() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.9f)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        val idx = clusterer.assign(floatArrayOf(0.99f, 0.01f, 0f))
        assertEquals(0, idx)
        assertEquals(1, clusterer.numSpeakersFound)
    }

    @Test
    fun dissimilarVectorCreatesNewCluster() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.9f)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        val idx = clusterer.assign(floatArrayOf(0f, 1f, 0f))
        assertEquals(1, idx)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun aClearlyDistinctVoiceMayExceedTheUsersEstimate() {
        // DEVELOPMENT_PLAN.md §29.4 W2: the count is a prior, not a cap. Someone says "2 of us",
        // a third clearly-different voice speaks -- it must get its own slot, not be folded into
        // whichever of the two it happens to resemble slightly more. This is the exact case that
        // used to lose a real person for the rest of the session.
        val clusterer = OnlineClusterer(expectedSpeakers = 2, similarityThreshold = 0.4f)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        clusterer.assign(floatArrayOf(0f, 1f, 0f))

        val idx = clusterer.assign(floatArrayOf(0f, 0f, 1f)) // orthogonal: similarity 0.0 to both

        assertEquals(2, idx)
        assertEquals(3, clusterer.numSpeakersFound)
    }

    @Test
    fun eachSpeakerPastTheEstimateIsHarderToAddThanTheLast() {
        // The prior isn't a free pass past the estimate: the bar a segment must *fail* to earn a
        // new slot drops by overflowMargin per speaker beyond it, so noise-level near-misses stop
        // spawning slots even though a genuinely orthogonal voice still can.
        val clusterer = OnlineClusterer(
            expectedSpeakers = 2,
            similarityThreshold = 0.4f,
            overflowMargin = 0.15f,
        )
        assertEquals(0.4f, clusterer.matchThresholdAt(0), 1e-6f)
        assertEquals(0.4f, clusterer.matchThresholdAt(1), 1e-6f)
        assertEquals(0.25f, clusterer.matchThresholdAt(2), 1e-6f) // at the estimate
        assertEquals(0.10f, clusterer.matchThresholdAt(3), 1e-6f) // one past it
        assertTrue(clusterer.matchThresholdAt(6) < 0f) // eventually nothing new is created at all
    }

    @Test
    fun aMarginalVoicePastTheEstimateJoinsAnExistingSpeakerInstead() {
        // Same setup as the test above, but the newcomer is only *slightly* different (similarity
        // 0.3 to an existing centroid): below the base 0.4 threshold, so pre-§29.4 it would have
        // created a slot if one were free -- past the estimate it must not.
        val clusterer = OnlineClusterer(
            expectedSpeakers = 1,
            similarityThreshold = 0.4f,
            overflowMargin = 0.15f,
        )
        clusterer.assign(floatArrayOf(1f, 0f))
        // cos(angle) = 0.3 against (1,0)
        val marginal = floatArrayOf(0.3f, kotlin.math.sqrt(1f - 0.3f * 0.3f))

        val idx = clusterer.assign(marginal)

        assertEquals(0, idx)
        assertEquals(1, clusterer.numSpeakersFound)
    }

    @Test
    fun seedingIsBoundedByTheHardMaxNotTheUsersEstimate() {
        // A remembered speaker turning up beyond the user's rough guess is exactly what the prior
        // exists to allow, so seeding must not be truncated to the estimate (§11.2 + §29.4 W2).
        val clusterer = OnlineClusterer(expectedSpeakers = 2, hardMaxSpeakers = 4)
        val seeded = clusterer.seed(
            listOf(
                floatArrayOf(1f, 0f, 0f, 0f),
                floatArrayOf(0f, 1f, 0f, 0f),
                floatArrayOf(0f, 0f, 1f, 0f),
            ),
        )
        assertEquals(3, seeded)
        assertEquals(3, clusterer.numSpeakersFound)
    }

    @Test
    fun overflowBeyondTheHardMaxAssignsNearestExisting() {
        val clusterer = OnlineClusterer(expectedSpeakers = 2, similarityThreshold = 0.99f, hardMaxSpeakers = 2)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        clusterer.assign(floatArrayOf(0f, 1f, 0f))
        val idx = clusterer.assign(floatArrayOf(0f, 0f, 1f))
        assertTrue(idx == 0 || idx == 1)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun overflowReclaimsTheGivenEvictableSlotInsteadOfFoldingIntoNearest() {
        // DEVELOPMENT_PLAN.md: a noise/echo blip claiming a slot must not block a real speaker
        // out forever once every slot is full -- the caller (AudioCaptureService) identifies which
        // slot is evictable; this class just has to actually reclaim it rather than ignore it.
        val clusterer = OnlineClusterer(expectedSpeakers = 2, similarityThreshold = 0.99f, hardMaxSpeakers = 2)
        clusterer.assign(floatArrayOf(1f, 0f, 0f)) // slot 0, "real" speaker
        clusterer.assign(floatArrayOf(0f, 1f, 0f)) // slot 1, the "noise" blip

        val idx = clusterer.assign(floatArrayOf(0f, 0f, 1f), evictableSlot = 1)

        assertEquals(1, idx)
        assertEquals(2, clusterer.numSpeakersFound)
        // Slot 1 must now genuinely be the new speaker's centroid, not folded/averaged with the
        // evicted one -- a later segment close to (0,0,1) should match it directly.
        val nextIdx = clusterer.assign(floatArrayOf(0f, 0f, 0.95f))
        assertEquals(1, nextIdx)
    }

    @Test
    fun evictableSlotIsIgnoredWhenThereIsRoomOrAGoodMatch() {
        // evictableSlot must only ever matter in the exact overflow case -- passing one when it
        // isn't needed must not change ordinary behavior.
        val roomy = OnlineClusterer(expectedSpeakers = 3, similarityThreshold = 0.9f)
        roomy.assign(floatArrayOf(1f, 0f, 0f))
        val newIdx = roomy.assign(floatArrayOf(0f, 1f, 0f), evictableSlot = 0)
        assertEquals(1, newIdx) // still got its own new slot, slot 0 was not touched
        assertEquals(2, roomy.numSpeakersFound)

        val matching = OnlineClusterer(expectedSpeakers = 1, similarityThreshold = 0.5f)
        matching.assign(floatArrayOf(1f, 0f))
        val matchedIdx = matching.assign(floatArrayOf(0.9f, 0.1f), evictableSlot = 0)
        assertEquals(0, matchedIdx) // matched normally, not "reclaimed"
    }

    @Test
    fun centroidUpdatesAsRunningMean() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.5f)
        clusterer.assign(floatArrayOf(1f, 0f))
        clusterer.assign(floatArrayOf(0f, 1f)) // similarity 0.0 < 0.5 -> new cluster, not a merge
        assertEquals(2, clusterer.numSpeakersFound)
        val idx = clusterer.assign(floatArrayOf(0.9f, 0.1f))
        assertEquals(0, idx)
    }

    @Test
    fun seedPrePopulatesSlotsBeforeAnyAssign() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.9f)
        val seeded = clusterer.seed(listOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f)))
        assertEquals(2, seeded)
        assertEquals(2, clusterer.numSpeakersFound)

        // A vector close to the second seeded profile should match its slot (index 1), not
        // create a new one.
        val idx = clusterer.assign(floatArrayOf(0f, 0.99f, 0.01f))
        assertEquals(1, idx)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun seedTruncatesToTheHardMaxAndReturnsHowManyWereSeeded() {
        // Truncation is bounded by the absolute limit, not the user's estimate -- changed
        // deliberately in §29.4 W2 when the estimate became a prior (this test previously asserted
        // truncation at the estimate, which would now discard a remembered speaker for no reason).
        val clusterer = OnlineClusterer(expectedSpeakers = 2, similarityThreshold = 0.9f, hardMaxSpeakers = 2)
        val seeded = clusterer.seed(
            listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(0.5f, 0.5f)),
        )
        assertEquals(2, seeded)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun seedAfterAssignThrows() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6)
        clusterer.assign(floatArrayOf(1f, 0f))
        try {
            clusterer.seed(listOf(floatArrayOf(0f, 1f)))
            org.junit.Assert.fail("expected seed() after assign() to throw")
        } catch (e: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun currentCentroidsReflectsRunningMeanAndIsADefensiveCopy() {
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.5f)
        clusterer.assign(floatArrayOf(1f, 0f))
        clusterer.assign(floatArrayOf(0f, 1f))

        val snapshot = clusterer.currentCentroids()
        assertEquals(2, snapshot.size)
        assertEquals(1f, snapshot.getValue(0)[0], 1e-6f)

        // Mutating the returned array must not affect the clusterer's own state.
        snapshot.getValue(0)[0] = -99f
        val idx = clusterer.assign(floatArrayOf(0.9f, 0.1f))
        assertEquals(0, idx)
    }

    @Test
    fun similarityThresholdIsMutableAndTakesEffectImmediately() {
        // DEVELOPMENT_PLAN.md: live-adjustable clustering threshold -- similarityThreshold used
        // to be a constructor-only val; this is now a var, checked live on every assign() call,
        // not just at construction (AudioCaptureService.updateClusteringThreshold pushes exactly
        // this kind of live change into a running session's clusterer).
        val clusterer = OnlineClusterer(expectedSpeakers = 6, similarityThreshold = 0.99f)
        clusterer.assign(floatArrayOf(1f, 0f)) // cluster 0, centroid (1, 0)
        // cosine((0.6, 0.8), (1, 0)) = 0.6, below the strict 0.99 threshold -> a new cluster.
        val strictIdx = clusterer.assign(floatArrayOf(0.6f, 0.8f))
        assertEquals(1, strictIdx)
        assertEquals(2, clusterer.numSpeakersFound)

        // Loosen the threshold live, then assign a third, previously-unseen vector whose best
        // match is cluster 0 at the same 0.6 similarity (cosine((0.6, -0.8), (1, 0)) = 0.6, and
        // it's dissimilar to cluster 1's (0.6, 0.8) centroid) -- was below 0.99 a moment ago, now
        // above the loosened 0.5, so it must reuse cluster 0 instead of spawning a third cluster.
        clusterer.similarityThreshold = 0.5f
        val looseIdx = clusterer.assign(floatArrayOf(0.6f, -0.8f))
        assertEquals(0, looseIdx)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun cosineSimilarityMatchesExpectedValues() {
        assertEquals(1f, OnlineClusterer.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f)), 1e-6f)
        assertEquals(0f, OnlineClusterer.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(0f, OnlineClusterer.cosineSimilarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)), 1e-6f)
    }
}
