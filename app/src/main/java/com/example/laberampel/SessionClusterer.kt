package com.example.laberampel

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Periodic *global* re-clustering of a session's speaker embeddings (DEVELOPMENT_PLAN.md §29.4 W2).
 *
 * [OnlineClusterer] commits each segment to a slot the instant it arrives and never revisits that
 * decision, which is what a live display needs but also means an early mistake (two people merged
 * while both had said very little, a slot claimed by a cough) is permanent. This class keeps the
 * session's embeddings in memory and re-derives *every* assignment from scratch every few seconds,
 * so early mistakes get corrected once there is enough evidence to see them.
 *
 * **This does not weaken the privacy guarantee.** Embeddings live in this object's own heap for
 * the session and are dropped when it is; nothing is written to disk, and the app still has no
 * network permission. The one consent-gated persistence path remains [SpeakerProfileStore], which
 * this class never touches. `PrivacyStorageAuditTest` covers exactly this.
 *
 * Measured before being built, not after (`research/scripts/evaluate_session_reclustering.py`,
 * `research/results/session_reclustering.md`). On the composed 5-6 speaker sessions with the
 * speaker count left at the app's default of 3 -- the case that actually happens -- mean
 * per-speaker share error goes from 9.1 pp (incremental only) to 6.1 pp, and the number of
 * speakers shown from 4.2 to 5.5 against a true 5-6. That sweep also produced the parameter values
 * below and one genuine trap, recorded in [HINT_PENALTY].
 *
 * Not thread-safe; call from the single capture coroutine, like the rest of the pipeline.
 */
class SessionClusterer(
    private val expectedSpeakers: Int,
    private val hardMaxSpeakers: Int = OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS,
    private val maxSegments: Int = MAX_SEGMENTS,
) {
    private val embeddings = ArrayList<FloatArray>()
    private val durationsMs = ArrayList<Long>()

    // The slot OnlineClusterer gave each retained segment. Re-derived clusters are matched onto
    // *these* rather than onto this class's own previous output, which is what lets periodic
    // re-clustering improve the totals without disturbing anything built on slot identity:
    // remembered-speaker seeding (§11.2), eviction (§25), and the names and colours a person has
    // already assigned all keep working untouched, because the slot numbering stays theirs.
    private val onlineSlots = ArrayList<Int>()

    /** Totals for segments that arrived after [maxSegments] was reached: counted against their
     * online slot, but not kept for re-clustering. See [add]. */
    private val overflowDurationsMs = HashMap<Int, Long>()

    private var centroids: Array<FloatArray>? = null
    private var labels = IntArray(0)
    private var chosenK = expectedSpeakers.coerceIn(1, hardMaxSpeakers)

    /** How many segments are held for re-clustering. Bounded by [maxSegments]. */
    val bufferedSegments: Int get() = embeddings.size

    /** Distinct slots in the most recent [recluster]'s output. */
    val numSpeakersFound: Int get() = if (labels.isEmpty()) 0 else labels.distinct().size

    /**
     * Adds one completed segment, along with the slot [OnlineClusterer] assigned it to.
     *
     * Past [maxSegments] the embedding is no longer retained: an hour-plus session would otherwise
     * grow without bound, and the clustering is long since determined by then. Its duration is
     * still counted against its online slot, so totals stay complete -- the segment just no longer
     * gets a vote on where the centroids are.
     */
    fun add(embedding: FloatArray, durationMs: Long, onlineSlot: Int) {
        if (embeddings.size < maxSegments) {
            embeddings.add(normalized(embedding))
            durationsMs.add(durationMs)
            onlineSlots.add(onlineSlot)
        } else {
            overflowDurationsMs[onlineSlot] = (overflowDurationsMs[onlineSlot] ?: 0L) + durationMs
        }
    }

    /**
     * Which speaker slots look like they are holding more than one person
     * (DEVELOPMENT_PLAN.md §30.11, [BlendedSlotDetector]).
     *
     * Uses the segment buffer this class already keeps, grouped by the slot `OnlineClusterer`
     * assigned -- so it costs no extra memory and stays useful even with whole-session
     * re-clustering switched off (§30.9), which is the configuration that ships.
     *
     * Advisory only: nothing downstream changes what it counts or how it labels anyone. The result
     * is shown to the person, whose room it is and who can tell in one glance whether two people
     * really are sharing a row.
     */
    fun blendedSlots(): Set<Int> {
        val bySlot = HashMap<Int, MutableList<FloatArray>>()
        for (i in embeddings.indices) {
            bySlot.getOrPut(onlineSlots[i]) { mutableListOf() }.add(embeddings[i])
        }
        return bySlot.filterValues { BlendedSlotDetector.isBlended(it) }.keys
    }

    /**
     * Re-clusters everything buffered and returns slot -> total duration.
     *
     * Slot identities are preserved: the fresh clustering is matched onto [OnlineClusterer]'s own
     * slot ids by shared segment mass (see [matchOntoOnlineSlots]), so "speaker 2" keeps meaning
     * the same person. That matters more than it sounds -- without it, every refresh could permute
     * the labels and the UI would shuffle names, colours and rows in front of people
     * mid-conversation, which reads as broken even when the underlying maths improved.
     *
     * [rechooseK] asks for the speaker count to be re-selected (see [chooseK]); the caller does
     * this on a slower cadence than re-clustering itself, since it is the expensive part.
     */
    fun recluster(rechooseK: Boolean): Map<Int, Long> {
        if (embeddings.size < MIN_SEGMENTS_TO_CLUSTER) return currentTotals()

        if (rechooseK || centroids == null) {
            chosenK = chooseK()
            centroids = null // a changed K invalidates the warm start
        }
        val k = chosenK.coerceIn(1, embeddings.size)

        val (freshLabels, freshCentroids) = sphericalKMeans(k, centroids)
        val mapping = matchOntoOnlineSlots(freshLabels, k)

        labels = IntArray(freshLabels.size) { mapping[freshLabels[it]] }
        centroids = freshCentroids
        return currentTotals()
    }

    private fun currentTotals(): Map<Int, Long> {
        val totals = HashMap<Int, Long>()
        for (i in embeddings.indices) {
            // Before the first successful re-cluster, fall back to the online assignment, so the
            // totals this returns are never worse than what the incremental path already had.
            val slot = if (i < labels.size) labels[i] else onlineSlots[i]
            totals[slot] = (totals[slot] ?: 0L) + durationsMs[i]
        }
        for ((slot, ms) in overflowDurationsMs) totals[slot] = (totals[slot] ?: 0L) + ms
        return totals
    }

    /**
     * Picks the speaker count near the user's estimate by penalised mean silhouette.
     *
     * The estimate stays a prior here exactly as it is in [OnlineClusterer]: K may range from one
     * below it to [K_RANGE_ABOVE_HINT] above, with [HINT_PENALTY] charged per speaker of deviation.
     */
    private fun chooseK(): Int {
        val lo = maxOf(2, expectedSpeakers - 1)
        val hi = minOf(hardMaxSpeakers, expectedSpeakers + K_RANGE_ABOVE_HINT, embeddings.size - 1)
        if (hi < lo) return maxOf(1, minOf(expectedSpeakers, embeddings.size))
        val sample = silhouetteSample()
        var bestK = lo
        var bestScore = -Float.MAX_VALUE
        for (k in lo..hi) {
            val (candidateLabels, _) = sphericalKMeans(k, null)
            val score = meanSilhouette(sample, candidateLabels) - HINT_PENALTY * abs(k - expectedSpeakers)
            if (score > bestScore) {
                bestScore = score
                bestK = k
            }
        }
        return bestK
    }

    /** Indices used for the silhouette estimate, evenly spread so cost stays bounded on a long
     * session rather than growing with its length (silhouette is quadratic in sample size). */
    private fun silhouetteSample(): IntArray {
        val n = embeddings.size
        if (n <= SILHOUETTE_SAMPLE) return IntArray(n) { it }
        val step = n.toFloat() / SILHOUETTE_SAMPLE
        return IntArray(SILHOUETTE_SAMPLE) { (it * step).toInt().coerceAtMost(n - 1) }
    }

    private fun meanSilhouette(sample: IntArray, candidateLabels: IntArray): Float {
        val distinct = sample.map { candidateLabels[it] }.distinct()
        if (distinct.size < 2) return -1f
        var total = 0f
        var counted = 0
        for (i in sample) {
            val own = candidateLabels[i]
            var sameSum = 0f
            var sameCount = 0
            val otherSums = HashMap<Int, Float>()
            val otherCounts = HashMap<Int, Int>()
            for (j in sample) {
                if (i == j) continue
                val distance = 1f - dot(embeddings[i], embeddings[j])
                val label = candidateLabels[j]
                if (label == own) {
                    sameSum += distance
                    sameCount++
                } else {
                    otherSums[label] = (otherSums[label] ?: 0f) + distance
                    otherCounts[label] = (otherCounts[label] ?: 0) + 1
                }
            }
            if (sameCount == 0 || otherCounts.isEmpty()) continue
            val a = sameSum / sameCount
            val b = otherSums.minOf { (label, sum) -> sum / (otherCounts[label] ?: 1) }
            val denominator = maxOf(a, b)
            if (denominator > 0f) {
                total += (b - a) / denominator
                counted++
            }
        }
        return if (counted == 0) -1f else total / counted
    }

    /** Spherical k-means (cosine), warm-started from [initial] when its size matches K. */
    private fun sphericalKMeans(k: Int, initial: Array<FloatArray>?): Pair<IntArray, Array<FloatArray>> {
        val n = embeddings.size
        var current = if (initial != null && initial.size == k) {
            Array(k) { initial[it].copyOf() }
        } else {
            // Deterministic, evenly-spread seeds rather than random: reproducible across runs and
            // devices, which matters for a test suite that has to assert on real behaviour.
            Array(k) { embeddings[(it.toLong() * n / k).toInt().coerceIn(0, n - 1)].copyOf() }
        }
        var assignment = IntArray(n)
        repeat(MAX_KMEANS_ITERATIONS) {
            var changed = false
            for (i in 0 until n) {
                var best = 0
                var bestSimilarity = -Float.MAX_VALUE
                for (c in 0 until k) {
                    val similarity = dot(embeddings[i], current[c])
                    if (similarity > bestSimilarity) {
                        bestSimilarity = similarity
                        best = c
                    }
                }
                if (assignment[i] != best) changed = true
                assignment[i] = best
            }
            val sums = Array(k) { FloatArray(embeddings[0].size) }
            val counts = IntArray(k)
            for (i in 0 until n) {
                val c = assignment[i]
                counts[c]++
                val embedding = embeddings[i]
                for (d in embedding.indices) sums[c][d] += embedding[d]
            }
            for (c in 0 until k) {
                if (counts[c] > 0) current[c] = normalized(sums[c])
            }
            if (!changed) return@repeat
        }
        return assignment to current
    }

    /**
     * Maps fresh cluster ids onto [OnlineClusterer]'s slot ids by shared segment mass, greedily
     * taking the largest overlap first.
     *
     * Matching onto the online slots rather than onto this class's own previous output is what
     * keeps a person's identity stable: slot 2 keeps meaning whoever the incremental clusterer has
     * been calling slot 2, so the name, colour and remembered-profile bookkeeping the UI holds
     * against that slot stay correct even though every assignment was just recomputed. Exact
     * optimal assignment would be defensible too, but with at most [hardMaxSpeakers] clusters and
     * overlaps that are usually near-unanimous, greedy picks the same pairing while staying
     * trivial to read.
     */
    private fun matchOntoOnlineSlots(freshLabels: IntArray, k: Int): IntArray {
        val slotCount = (onlineSlots.maxOrNull() ?: 0) + 1
        val overlap = Array(k) { IntArray(slotCount) }
        for (i in freshLabels.indices) overlap[freshLabels[i]][onlineSlots[i]]++

        val mapping = IntArray(k) { -1 }
        val taken = BooleanArray(slotCount)
        val candidates = ArrayList<Triple<Int, Int, Int>>()
        for (fresh in 0 until k) {
            for (slot in 0 until slotCount) {
                if (overlap[fresh][slot] > 0) candidates.add(Triple(overlap[fresh][slot], fresh, slot))
            }
        }
        candidates.sortByDescending { it.first }
        for ((_, fresh, slot) in candidates) {
            if (mapping[fresh] == -1 && !taken[slot]) {
                mapping[fresh] = slot
                taken[slot] = true
            }
        }
        // A cluster with no free online slot to claim is a speaker the incremental path never
        // separated out. Give it the next unused id rather than reusing someone else's, so a newly
        // distinguished person never inherits an existing name or colour.
        var next = slotCount
        for (fresh in 0 until k) {
            if (mapping[fresh] == -1) mapping[fresh] = next++
        }
        return mapping
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    private fun normalized(v: FloatArray): FloatArray {
        var norm = 0f
        for (value in v) norm += value * value
        norm = sqrt(norm)
        if (norm <= 1e-12f) return v.copyOf()
        return FloatArray(v.size) { v[it] / norm }
    }

    companion object {
        /** How often the totals are re-derived. Fast enough that the display keeps up with the
         * conversation, slow enough that the work is negligible next to the embedding model. */
        const val RECLUSTER_INTERVAL_MS = 10_000L

        /** The speaker count is re-selected on a slower cadence than re-clustering, because it is
         * the expensive part: it runs a k-means per candidate K plus a silhouette estimate. */
        const val RECHOOSE_K_INTERVAL_MS = 60_000L

        /** How far above the user's estimate K may go. Measured, see [HINT_PENALTY]. */
        const val K_RANGE_ABOVE_HINT = 4

        /**
         * Silhouette points charged per speaker of deviation from the user's estimate.
         *
         * **A trap worth not re-discovering**: the first value tried here was 0.04, which sounds
         * modest and is not. It made K collapse onto the estimate on every single session, which
         * re-created precisely the under-estimate failure the §29.4 W2 prior exists to fix -- on
         * the composed 5-6 speaker sessions at the app's default hint of 3, that scored 13.2 pp
         * mean share error against the incremental clusterer's 9.1 pp, i.e. re-clustering made
         * things clearly *worse*. At 0.01 the same code scores 6.1 pp. Kept non-zero so the user's
         * estimate still counts for something; do not raise it without re-running
         * `research/scripts/evaluate_session_reclustering.py`.
         */
        const val HINT_PENALTY = 0.01f

        /** Upper bound on retained segments, so a long session cannot grow memory without limit.
         * At roughly one segment per 1.5-2 s this is around three hours of speech; each embedding
         * is 192 floats, so the buffer tops out near 6 MB. Beyond it, segments still count toward
         * totals but stop being re-clustered (see [add]). */
        const val MAX_SEGMENTS = 8000

        /** Below this there is nothing meaningful to cluster; the incremental path carries the
         * session until then, which is also the window the UI honestly labels as warming up. */
        const val MIN_SEGMENTS_TO_CLUSTER = 8

        /** Silhouette is quadratic in sample size, so it is estimated from a bounded, evenly-spread
         * subsample rather than the whole session. */
        const val SILHOUETTE_SAMPLE = 200

        const val MAX_KMEANS_ITERATIONS = 25
    }
}
