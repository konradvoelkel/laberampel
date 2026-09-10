package com.example.laberampel

import kotlin.math.sqrt

/**
 * Notices when one speaker row is actually holding two people (DEVELOPMENT_PLAN.md §30.11).
 *
 * This exists because of a real field report: the owner's two ten-year-olds were counted as one
 * speaker, and the only remedy the app offered was a knob they had to know to turn — in the right
 * direction, which the hint text at the time got backwards. §30.10 then measured *why*: two
 * unrelated nine-to-eleven-year-olds are merged at the shipped threshold about three times as often
 * as two unrelated adults, and being of different sexes barely helps before puberty. So the case is
 * common enough to be worth detecting rather than leaving to the person to diagnose.
 *
 * **The statistic, and why it is not "these segments match the centroid weakly".** Weak matches
 * happen to single speakers all the time — quiet speech, short segments, someone turning away from
 * the phone. What distinguishes two people sharing a row is that the row's segments fall into *two
 * internally-tight groups that do not resemble each other*. So the slot's own embeddings are split
 * in two and the question asked directly:
 *
 *     score = (how tightly each half clusters) - (how much the two halves resemble each other)
 *
 * The subtraction matters. An absolute similarity between the halves is not comparable across
 * sessions: how tightly one person's segments cluster depends on the room, the distance to the
 * phone and the speaker themselves (measured range on real data: 0.35 to 0.91). Subtracting each
 * half's own cohesion cancels most of that. Near zero means one voice; large means two.
 *
 * **The bar was measured, not chosen**: `research/scripts/measure_blend_detection.py` scored 134
 * genuinely-merged pairs against 73 genuinely-single slots, using ground-truth speaker labels to
 * decide which was which. At [BLEND_SCORE_BAR] the detector catches **79 %** of merged pairs with
 * **1 %** false alarms; results in `research/results/blend_detection.md`.
 *
 * Known limit, stated because it shapes what the UI may claim: detection is strong when the two
 * people share the row roughly evenly, which is the reported case, and weak when one of them
 * contributes only a little of its speech. So a flag means "this row looks like two people"; the
 * absence of one does not mean a row is clean.
 */
object BlendedSlotDetector {

    /** Below this a two-way split is fitting noise rather than finding structure. */
    const val MIN_SEGMENTS = 10

    /** Each half must hold at least this share of the slot's segments; a sliver is not a person. */
    const val MIN_SIDE_FRACTION = 0.25f

    /** Measured operating point: 79 % of merged pairs caught, 1 % false alarms. */
    const val BLEND_SCORE_BAR = 0.10f

    /**
     * At most this many of a slot's segments are examined, spread evenly across the session.
     *
     * Not an approximation for its own sake: the seeding below compares every pair, so an
     * unbounded slot would be O(n^2) in a coroutine that also has to keep up with the microphone --
     * a 45-minute session can buffer thousands of segments per slot, which would be tens of
     * millions of 192-dimensional dot products every check. Evenly spread rather than most-recent
     * so a person who joined the row late still shows up in the sample; the measured hit rate is
     * unchanged with this cap in place (`research/results/blend_detection.md`).
     */
    const val MAX_SEGMENTS_TO_JUDGE = 200

    private const val MAX_ITERATIONS = 25

    /**
     * How much more the slot's two halves resemble themselves than each other, or null when the
     * slot cannot be judged (too few segments, or no balanced two-way split exists).
     */
    fun score(embeddings: List<FloatArray>): Float? {
        if (embeddings.size < MIN_SEGMENTS) return null
        val vectors = subsample(embeddings).map(::normalized)
        val (assignment, centroids) = twoMeans(vectors)

        val smaller = minOf(assignment.count { it == 0 }, assignment.count { it == 1 })
        if (smaller < MIN_SIDE_FRACTION * vectors.size) return null

        var cohesion = 0f
        for (i in vectors.indices) cohesion += dot(vectors[i], centroids[assignment[i]])
        return cohesion / vectors.size - dot(centroids[0], centroids[1])
    }

    fun isBlended(embeddings: List<FloatArray>): Boolean = (score(embeddings) ?: return false) > BLEND_SCORE_BAR

    /**
     * Spherical 2-means. Seeded deterministically from the two most dissimilar vectors rather than
     * randomly: the same session must produce the same answer on every device and in every test
     * run, and for k=2 the farthest-apart pair is also the seeding least likely to converge onto a
     * split that ignores the structure it was meant to find.
     */
    private fun twoMeans(vectors: List<FloatArray>): Pair<IntArray, Array<FloatArray>> {
        var first = 0
        var second = 1
        var worst = Float.MAX_VALUE
        for (i in vectors.indices) {
            for (j in i + 1 until vectors.size) {
                val similarity = dot(vectors[i], vectors[j])
                if (similarity < worst) {
                    worst = similarity
                    first = i
                    second = j
                }
            }
        }
        var centroids = arrayOf(vectors[first].copyOf(), vectors[second].copyOf())
        val assignment = IntArray(vectors.size)
        repeat(MAX_ITERATIONS) {
            var changed = false
            for (i in vectors.indices) {
                val side = if (dot(vectors[i], centroids[0]) >= dot(vectors[i], centroids[1])) 0 else 1
                if (assignment[i] != side) {
                    assignment[i] = side
                    changed = true
                }
            }
            val sums = Array(2) { FloatArray(vectors[0].size) }
            val counts = IntArray(2)
            for (i in vectors.indices) {
                val side = assignment[i]
                counts[side]++
                for (d in vectors[i].indices) sums[side][d] += vectors[i][d]
            }
            centroids = Array(2) { side ->
                if (counts[side] == 0) centroids[side] else normalized(sums[side])
            }
            if (!changed) return assignment to centroids
        }
        return assignment to centroids
    }

    private fun subsample(embeddings: List<FloatArray>): List<FloatArray> {
        if (embeddings.size <= MAX_SEGMENTS_TO_JUDGE) return embeddings
        return List(MAX_SEGMENTS_TO_JUDGE) { embeddings[it.toLong().times(embeddings.size).div(MAX_SEGMENTS_TO_JUDGE).toInt()] }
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
}
