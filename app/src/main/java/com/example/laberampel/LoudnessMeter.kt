package com.example.laberampel

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Per-speaker loudness (DEVELOPMENT_PLAN.md §34.5): RMS over each segment's int16 samples in
 * dBFS, a duration-weighted mean per slot, and the difference of that mean to the
 * duration-weighted session mean. Only the *relative* number is ever shown ("louder than the
 * group by 4 dB"), only past a 3 dB difference, and only when the person asked for it: phones
 * apply automatic gain unevenly, and a nearer person is a louder one, so this is a hint about who
 * might be drowning whom out, never a measurement. The rationale page says so.
 *
 * Pure Kotlin; synchronised for the same reason as [TurnTracker].
 */
class LoudnessMeter {

    private class SlotState {
        var weightedDbSum = 0.0
        var weightMs = 0L
    }

    private val slots = mutableMapOf<Int, SlotState>()
    private var sessionWeightedDbSum = 0.0
    private var sessionWeightMs = 0L

    /** Records a segment that measured [dbfs] (see [dbfs]) over [durationMs] for [slot]. */
    @Synchronized
    fun addSegment(slot: Int, dbfs: Float, durationMs: Long) {
        if (durationMs <= 0 || !dbfs.isFinite()) return
        val state = slots.getOrPut(slot) { SlotState() }
        state.weightedDbSum += dbfs.toDouble() * durationMs
        state.weightMs += durationMs
        sessionWeightedDbSum += dbfs.toDouble() * durationMs
        sessionWeightMs += durationMs
    }

    @Synchronized
    fun resetSlot(slot: Int) {
        val removed = slots.remove(slot) ?: return
        sessionWeightedDbSum -= removed.weightedDbSum
        sessionWeightMs -= removed.weightMs
    }

    @Synchronized
    fun reset() {
        slots.clear()
        sessionWeightedDbSum = 0.0
        sessionWeightMs = 0L
    }

    /** Duration-weighted mean level of one slot in dBFS, or null before it has any speech. */
    @Synchronized
    fun slotMeanDb(slot: Int): Float? = slots[slot]?.let { (it.weightedDbSum / it.weightMs).toFloat() }

    /** Duration-weighted mean level over every slot, or null before any speech. */
    @Synchronized
    fun sessionMeanDb(): Float? =
        if (sessionWeightMs == 0L) null else (sessionWeightedDbSum / sessionWeightMs).toFloat()

    /** How far one slot's mean sits from the session's mean, in dB (positive = louder). */
    @Synchronized
    fun relativeDb(slot: Int): Float? {
        val slotMean = slotMeanDb(slot) ?: return null
        val session = sessionMeanDb() ?: return null
        return slotMean - session
    }

    /** Every slot's [relativeDb] at once, for a StateFlow snapshot. */
    @Synchronized
    fun relativeDbSnapshot(): Map<Int, Float> = slots.keys.mapNotNull { slot -> relativeDb(slot)?.let { slot to it } }.toMap()

    companion object {
        /** The marker is shown only past this difference (§34.5): below it the number is inside
         * the noise of where people sit. */
        const val SHOW_ABOVE_DB = 3f

        /** Floor for a digitally silent segment, so the maths never sees -infinity. */
        const val SILENCE_DBFS = -100f

        /** RMS of int16 samples in dBFS: 20·log10(rms / 32768). */
        fun dbfs(samples: ShortArray, length: Int = samples.size): Float {
            if (length <= 0) return SILENCE_DBFS
            var sumSquares = 0.0
            for (i in 0 until length) {
                val s = samples[i].toDouble()
                sumSquares += s * s
            }
            val rms = sqrt(sumSquares / length)
            if (rms <= 0.0) return SILENCE_DBFS
            return (20.0 * log10(rms / 32768.0)).toFloat().coerceAtLeast(SILENCE_DBFS)
        }
    }
}
