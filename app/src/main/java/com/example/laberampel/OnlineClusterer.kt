package com.example.laberampel

import kotlin.math.sqrt

/**
 * Kotlin port of research/src/laberampel_research/clustering.py's OnlineClusterer -- leader-
 * follower / online agglomerative clustering on a running-mean centroid per speaker slot, cosine
 * similarity, processed strictly in time order (no lookahead, matching the streaming constraint
 * the app has to operate under). [similarityThreshold] defaults to candidate C's representative
 * value from the DEVELOPMENT_PLAN.md §3.2 research sweeps.
 *
 * Deliberately not porting merge_similar_clusters (the research post-hoc merge pass): results
 * were mixed for candidate C (research/README.md "Clustering policy tuning"), and the project
 * owner's direction was to stop tuning and ship what's measured.
 */
class OnlineClusterer(
    private val maxSpeakers: Int,
    @Volatile var similarityThreshold: Float = DEFAULT_SIMILARITY_THRESHOLD,
) {
    // Mutable (not the constructor-only val it used to be) so a running session's threshold can
    // be adjusted live from Settings (AudioCaptureService.updateClusteringThreshold) -- @Volatile
    // is sufficient rather than a lock: it's a single primitive field read once per assign() call,
    // no compound read-modify-write, and there's exactly one writer (the UI thread) and one reader
    // (the capture coroutine).
    private val centroids = mutableListOf<FloatArray>()
    private val counts = mutableListOf<Int>()

    val numSpeakersFound: Int get() = centroids.size

    /**
     * Pre-populates centroid slots 0..[seedCentroids].lastIndex before any real audio arrives --
     * used to seed remembered speakers (DEVELOPMENT_PLAN.md §11.2) so a returning voice can match
     * an existing profile from the first segment instead of starting cold. Must be called before
     * the first [assign] call; [seedCentroids] each start with count=1 like a first-seen cluster,
     * so they update as a running mean same as any other slot from here on (a remembered profile
     * isn't frozen -- it keeps adapting within the session, same as everything else).
     *
     * Truncated to [maxSpeakers] if given more centroids than the session's speaker cap --
     * callers should order [seedCentroids] by priority (e.g. most-recently-seen first) so
     * truncation drops the least-recently-seen ones, not an arbitrary subset. Returns how many
     * were actually seeded, so the caller can align its own slot -> identity bookkeeping.
     */
    fun seed(seedCentroids: List<FloatArray>): Int {
        check(centroids.isEmpty()) { "seed() must be called before any assign()" }
        val toSeed = seedCentroids.take(maxSpeakers)
        toSeed.forEach { newCluster(it) }
        return toSeed.size
    }

    /** Defensive-copy snapshot of each slot's current running-mean centroid. */
    fun currentCentroids(): Map<Int, FloatArray> =
        centroids.indices.associateWith { centroids[it].copyOf() }

    /**
     * Returns a 0-based speaker slot index for this segment's embedding, updating that slot's
     * running-mean centroid. Creates a new slot if nothing existing matches closely enough and
     * the speaker cap hasn't been reached; otherwise assigns to the nearest existing slot
     * regardless of similarity (fold overflow into an existing slot rather than crash or
     * silently misattribute, DEVELOPMENT_PLAN.md §2).
     */
    fun assign(embedding: FloatArray): Int {
        if (centroids.isEmpty()) return newCluster(embedding)

        var bestIdx = 0
        var bestSimilarity = cosineSimilarity(embedding, centroids[0])
        for (i in 1 until centroids.size) {
            val similarity = cosineSimilarity(embedding, centroids[i])
            if (similarity > bestSimilarity) {
                bestSimilarity = similarity
                bestIdx = i
            }
        }

        if (bestSimilarity >= similarityThreshold) {
            update(bestIdx, embedding)
            return bestIdx
        }
        if (centroids.size < maxSpeakers) {
            return newCluster(embedding)
        }
        update(bestIdx, embedding)
        return bestIdx
    }

    private fun newCluster(embedding: FloatArray): Int {
        centroids.add(embedding.copyOf())
        counts.add(1)
        return centroids.size - 1
    }

    private fun update(idx: Int, embedding: FloatArray) {
        val n = counts[idx]
        val centroid = centroids[idx]
        for (i in centroid.indices) {
            centroid[i] = (centroid[i] * n + embedding[i]) / (n + 1)
        }
        counts[idx] = n + 1
    }

    companion object {
        const val DEFAULT_SIMILARITY_THRESHOLD = 0.4f

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            var dot = 0f
            var normA = 0f
            var normB = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                normA += a[i] * a[i]
                normB += b[i] * b[i]
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom == 0f) 0f else dot / denom
        }
    }
}
