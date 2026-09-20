package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LevelMeter]: the level-only mode's EMA in dBFS, the bands, and the above-line share (§34.5). */
class LevelMeterTest {

    private val frameMs = 512f * 1000f / 16000f // 32 ms

    private fun constant(amplitude: Int) = ShortArray(512) { amplitude.toShort() }

    @Test
    fun firstFrameSetsTheLevelDirectlyAndSilenceIsTheFloor() {
        val meter = LevelMeter(frameMs)
        assertEquals(0f, meter.acceptFrame(constant(32767)), 0.01f)
        val quiet = LevelMeter(frameMs)
        assertEquals(LoudnessMeter.SILENCE_DBFS, quiet.acceptFrame(constant(0)), 1e-6f)
    }

    @Test
    fun emaDecaysWithATimeConstantOfAboutThreeHundredMilliseconds() {
        val meter = LevelMeter(frameMs, timeConstantMs = 300f)
        meter.acceptFrame(constant(32767)) // full scale, 0 dBFS
        // After one time constant (~9.4 frames) of silence the power has fallen to 1/e: -4.34 dB.
        var db = 0f
        repeat(9) { db = meter.acceptFrame(constant(0)) }
        assertTrue("expected roughly -4 dB after ~300 ms, got $db", db in -5f..-3.5f)
        // And keeps falling: after ~3 s of silence it is far below any line.
        repeat(90) { db = meter.acceptFrame(constant(0)) }
        assertTrue(db < -35f)
    }

    @Test
    fun bandsFollowTheLineAndTheSixDecibelMargin() {
        assertEquals(LevelMeter.Band.ABOVE, LevelMeter.bandFor(-18f, lineDb = -18f))
        assertEquals(LevelMeter.Band.NEAR, LevelMeter.bandFor(-18.1f, lineDb = -18f))
        assertEquals(LevelMeter.Band.NEAR, LevelMeter.bandFor(-24f, lineDb = -18f))
        assertEquals(LevelMeter.Band.BELOW, LevelMeter.bandFor(-24.1f, lineDb = -18f))
    }

    @Test
    fun fractionAboveLineCountsFramesAgainstTheLineInForceAtTheTime() {
        val meter = LevelMeter(frameMs, lineDb = -18f)
        repeat(3) { meter.acceptFrame(constant(32767)) } // 0 dBFS: above
        meter.lineDb = 10f // nothing can be above full scale plus ten
        repeat(1) { meter.acceptFrame(constant(32767)) }
        assertEquals(4, meter.framesSeen)
        assertEquals(3, meter.framesAboveLine)
        assertEquals(0.75f, meter.fractionAboveLine, 1e-6f)
    }
}
