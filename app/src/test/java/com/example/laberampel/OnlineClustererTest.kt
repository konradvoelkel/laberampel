package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mirrors research/tests/test_clustering.py's OnlineClusterer cases (excluding the merge-pass
 * tests -- merge_similar_clusters was deliberately not ported, see DEVELOPMENT_PLAN.md §4). */
class OnlineClustererTest {

    @Test
    fun firstSegmentCreatesClusterZero() {
        val clusterer = OnlineClusterer(maxSpeakers = 6, similarityThreshold = 0.9f)
        val idx = clusterer.assign(floatArrayOf(1f, 0f, 0f))
        assertEquals(0, idx)
        assertEquals(1, clusterer.numSpeakersFound)
    }

    @Test
    fun similarVectorReusesExistingCluster() {
        val clusterer = OnlineClusterer(maxSpeakers = 6, similarityThreshold = 0.9f)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        val idx = clusterer.assign(floatArrayOf(0.99f, 0.01f, 0f))
        assertEquals(0, idx)
        assertEquals(1, clusterer.numSpeakersFound)
    }

    @Test
    fun dissimilarVectorCreatesNewCluster() {
        val clusterer = OnlineClusterer(maxSpeakers = 6, similarityThreshold = 0.9f)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        val idx = clusterer.assign(floatArrayOf(0f, 1f, 0f))
        assertEquals(1, idx)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun overflowBeyondMaxSpeakersAssignsNearestExisting() {
        val clusterer = OnlineClusterer(maxSpeakers = 2, similarityThreshold = 0.99f)
        clusterer.assign(floatArrayOf(1f, 0f, 0f))
        clusterer.assign(floatArrayOf(0f, 1f, 0f))
        val idx = clusterer.assign(floatArrayOf(0f, 0f, 1f))
        assertTrue(idx == 0 || idx == 1)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun centroidUpdatesAsRunningMean() {
        val clusterer = OnlineClusterer(maxSpeakers = 6, similarityThreshold = 0.5f)
        clusterer.assign(floatArrayOf(1f, 0f))
        clusterer.assign(floatArrayOf(0f, 1f)) // similarity 0.0 < 0.5 -> new cluster, not a merge
        assertEquals(2, clusterer.numSpeakersFound)
        val idx = clusterer.assign(floatArrayOf(0.9f, 0.1f))
        assertEquals(0, idx)
    }

    @Test
    fun seedPrePopulatesSlotsBeforeAnyAssign() {
        val clusterer = OnlineClusterer(maxSpeakers = 6, similarityThreshold = 0.9f)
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
    fun seedTruncatesToMaxSpeakersAndReturnsHowManyWereSeeded() {
        val clusterer = OnlineClusterer(maxSpeakers = 2, similarityThreshold = 0.9f)
        val seeded = clusterer.seed(
            listOf(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f), floatArrayOf(0.5f, 0.5f)),
        )
        assertEquals(2, seeded)
        assertEquals(2, clusterer.numSpeakersFound)
    }

    @Test
    fun seedAfterAssignThrows() {
        val clusterer = OnlineClusterer(maxSpeakers = 6)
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
        val clusterer = OnlineClusterer(maxSpeakers = 6, similarityThreshold = 0.5f)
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
    fun cosineSimilarityMatchesExpectedValues() {
        assertEquals(1f, OnlineClusterer.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f)), 1e-6f)
        assertEquals(0f, OnlineClusterer.cosineSimilarity(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(0f, OnlineClusterer.cosineSimilarity(floatArrayOf(0f, 0f), floatArrayOf(1f, 0f)), 1e-6f)
    }
}
