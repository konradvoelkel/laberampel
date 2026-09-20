package com.example.laberampel

import kotlin.math.exp
import kotlin.math.log10

/**
 * The level-only mode's meter (DEVELOPMENT_PLAN.md §34.5): RMS power per frame, smoothed by an
 * exponential moving average with a [timeConstantMs] time constant, reported in dBFS. The EMA runs
 * on power (the mean square), not on decibels: that is what a sound level meter's "slow"/"fast"
 * setting does, and it means a single loud clap decays over a few hundred milliseconds instead of
 * jumping the reading.
 *
 * Also keeps the "too loud" bookkeeping: the line in dBFS, and how many frames sat above it out of
 * all frames seen, for the summary's "x % of the session above the line". Frames are counted
 * whether or not anyone is speaking -- the question in a classroom is how loud the room is, not
 * how loud the speech is.
 *
 * Pure Kotlin; the capture coroutine is the only writer, the UI reads the volatile fields.
 */
class LevelMeter(
    private val frameMs: Float,
    private val timeConstantMs: Float = TIME_CONSTANT_MS,
    lineDb: Float = AppSettings.DEFAULT_TOO_LOUD_LINE_DB,
) {
    private val alpha: Double = 1.0 - exp(-(frameMs / timeConstantMs).toDouble())
    private var emaPower: Double = 0.0
    private var primed = false

    @Volatile
    var lineDb: Float = lineDb

    @Volatile
    var levelDb: Float = LoudnessMeter.SILENCE_DBFS
        private set

    @Volatile
    var framesSeen: Long = 0L
        private set

    @Volatile
    var framesAboveLine: Long = 0L
        private set

    /** Feeds one frame and returns the smoothed level in dBFS. */
    fun acceptFrame(frame: ShortArray, length: Int = frame.size): Float {
        var sumSquares = 0.0
        for (i in 0 until length) {
            val s = frame[i].toDouble()
            sumSquares += s * s
        }
        val power = if (length > 0) sumSquares / length else 0.0
        emaPower = if (primed) emaPower + alpha * (power - emaPower) else power
        primed = true
        val db = if (emaPower <= 0.0) {
            LoudnessMeter.SILENCE_DBFS
        } else {
            (10.0 * log10(emaPower / FULL_SCALE_POWER)).toFloat().coerceAtLeast(LoudnessMeter.SILENCE_DBFS)
        }
        levelDb = db
        framesSeen += 1
        if (db >= lineDb) framesAboveLine += 1
        return db
    }

    /** Share of frames so far that were above the line, 0..1. */
    val fractionAboveLine: Float
        get() = if (framesSeen == 0L) 0f else framesAboveLine.toFloat() / framesSeen.toFloat()

    /** Which of the three bands a level falls in relative to a line (§34.5): green below
     * line − [BAND_WIDTH_DB], amber within, red above. */
    enum class Band { BELOW, NEAR, ABOVE }

    companion object {
        const val TIME_CONSTANT_MS = 300f
        const val BAND_WIDTH_DB = 6f
        private const val FULL_SCALE_POWER = 32768.0 * 32768.0

        fun bandFor(levelDb: Float, lineDb: Float): Band = when {
            levelDb >= lineDb -> Band.ABOVE
            levelDb >= lineDb - BAND_WIDTH_DB -> Band.NEAR
            else -> Band.BELOW
        }
    }
}
