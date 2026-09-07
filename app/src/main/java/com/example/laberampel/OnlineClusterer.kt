package com.example.laberampel

import kotlin.math.sqrt

/**
 * Kotlin port of research/src/laberampel_research/clustering.py's OnlineClusterer -- leader-
 * follower / online agglomerative clustering on a running-mean centroid per speaker slot, cosine
 * similarity, processed strictly in time order (no lookahead, matching the streaming constraint
 * the app has to operate under). [similarityThreshold] defaults to candidate C's representative
 * value from the DEVELOPMENT_PLAN.md §3.2 research sweeps.
 *
 * **The speaker count is a prior, not a cap (DEVELOPMENT_PLAN.md §29.4 W2, 2026-09-07.)**
 * [expectedSpeakers] is what the user said when asked roughly how many people are in the room.
 * It used to be an absolute ceiling, which produced the failure mode §17/§25/§28 kept circling:
 * the clusterer filled *exactly* that many slots no matter what, so guessing high invented
 * speakers out of room noise and guessing low folded a real person into someone else's slot for
 * the rest of the session. Neither is what someone means by "about three of us". Now, once the
 * found-speaker count reaches [expectedSpeakers], each further speaker is made progressively
 * harder to create -- the similarity a segment must *fail* before it may start its own cluster
 * drops by [overflowMargin] per speaker past the prior -- so a genuinely distinct voice can still
 * become speaker 4 in a "3 people" session, while a noise blip cannot. [hardMaxSpeakers] remains
 * an absolute safety limit (bounded UI and memory), and is the only point at which the old
 * fold-into-nearest / evict behavior still applies.
 *
 * [overflowMargin]'s default was chosen by measurement, not taste: see
 * `research/scripts/evaluate_speaker_count_prior.py` and
 * `research/results/speaker_count_prior.md`, which swept it over 9 AMI meetings x 2 streams x
 * 3 possible user guesses. 0.15 gave the best DER, the displayed-speaker counts closest to the
 * truth at every guess, and recovered most of the under-guess case (the app's default of 3 in a
 * room of 4) that the hard cap simply could not.
 *
 * Deliberately not porting merge_similar_clusters (the research post-hoc merge pass): results
 * were mixed for candidate C (research/README.md "Clustering policy tuning"), and the project
 * owner's direction was to stop tuning and ship what's measured.
 */
class OnlineClusterer(
    private val expectedSpeakers: Int,
    @Volatile var similarityThreshold: Float = DEFAULT_SIMILARITY_THRESHOLD,
    private val hardMaxSpeakers: Int = DEFAULT_HARD_MAX_SPEAKERS,
    private val overflowMargin: Float = DEFAULT_OVERFLOW_MARGIN,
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
     * Truncated to [hardMaxSpeakers] if given more centroids than the absolute limit (**not** to
     * [expectedSpeakers]: remembered people who turn up beyond the user's rough guess are exactly
     * the case the prior is meant to accommodate) -- callers should order [seedCentroids] by
     * priority (e.g. most-recently-seen first) so truncation drops the least-recently-seen ones,
     * not an arbitrary subset. Returns how many were actually seeded, so the caller can align its
     * own slot -> identity bookkeeping.
     */
    fun seed(seedCentroids: List<FloatArray>): Int {
        check(centroids.isEmpty()) { "seed() must be called before any assign()" }
        val toSeed = seedCentroids.take(hardMaxSpeakers)
        toSeed.forEach { newCluster(it) }
        return toSeed.size
    }

    /** Defensive-copy snapshot of each slot's current running-mean centroid. */
    fun currentCentroids(): Map<Int, FloatArray> =
        centroids.indices.associateWith { centroids[it].copyOf() }

    /**
     * The similarity a segment must reach to join an existing slot, given how many speakers have
     * been found so far. Below the user's prior this is just [similarityThreshold]. At or past it,
     * the bar drops by [overflowMargin] for each speaker beyond the prior, which makes joining an
     * existing slot progressively easier and therefore creating a *new* one progressively harder.
     * Exposed (internal) so a test can assert the schedule directly rather than inferring it.
     */
    internal fun matchThresholdAt(speakersFound: Int): Float {
        val overflow = speakersFound - expectedSpeakers + 1
        if (overflow <= 0) return similarityThreshold
        return similarityThreshold - overflowMargin * overflow
    }

    /**
     * Returns a 0-based speaker slot index for this segment's embedding, updating that slot's
     * running-mean centroid. Creates a new slot if nothing existing matches closely enough and the
     * (progressively stricter, see [matchThresholdAt]) prior still permits one.
     *
     * At [hardMaxSpeakers] with no good match, the fallback used to unconditionally fold the
     * segment into the nearest existing slot -- which meant a single noise/echo blip misidentified
     * as a new speaker permanently occupied a slot for the rest of the session (real usage
     * feedback, DEVELOPMENT_PLAN.md §25). [evictableSlot], when given and only used in exactly
     * that situation, reclaims that slot for the new voice instead -- the caller
     * (AudioCaptureService) decides which slot (if any) is evictable, based on information this
     * class deliberately doesn't have (accumulated speaking duration, whether a slot was seeded
     * from a remembered profile); this class only needs to know *that* it may overwrite a given
     * index, not *why*. Still folds into the nearest match when no slot is evictable.
     *
     * Note this overflow path is much rarer since the speaker count became a prior: it now only
     * triggers at the absolute [hardMaxSpeakers] limit, not as soon as the user's own guess is
     * reached.
     */
    fun assign(embedding: FloatArray, evictableSlot: Int? = null): Int {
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

        if (bestSimilarity >= matchThresholdAt(centroids.size)) {
            update(bestIdx, embedding)
            return bestIdx
        }
        if (centroids.size < hardMaxSpeakers) {
            return newCluster(embedding)
        }
        if (evictableSlot != null) {
            centroids[evictableSlot] = embedding.copyOf()
            counts[evictableSlot] = 1
            return evictableSlot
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
        // DEVELOPMENT_PLAN.md §28 is the consolidated cross-reference for this and the other
        // diarization/slot tunables (expected speakers, segment-length bounds, evictable-slot
        // duration) and what's empirically known about how they interact -- read it before
        // retuning this value in isolation.
        const val DEFAULT_SIMILARITY_THRESHOLD = 0.4f

        // Absolute ceiling on concurrently-tracked speakers, independent of the user's own guess:
        // bounds memory and keeps the UI readable. Deliberately equal to MainActivity's own
        // MAX_SPEAKER_COUNT stepper limit and SpeakerProfileStore.MAX_PROFILES.
        const val DEFAULT_HARD_MAX_SPEAKERS = 8

        // How much harder each speaker past the user's prior is to create (DEVELOPMENT_PLAN.md
        // §29.4 W2). Measured, not guessed -- research/results/speaker_count_prior.md swept
        // 0.10-0.30 across 9 AMI meetings x 2 streams x 3 user guesses. 0.10 scored a marginally
        // better share error but visibly over-split (5.4 speakers shown for a true 4); 0.30
        // collapsed back toward the old hard-cap behavior. 0.15 had the best DER and the
        // displayed-speaker counts closest to the truth at every guess.
        const val DEFAULT_OVERFLOW_MARGIN = 0.15f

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
