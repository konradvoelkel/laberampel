package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** [LoudnessMeter]: dBFS from int16 samples and the duration-weighted relative marker (§34.5). */
class LoudnessMeterTest {

    private fun sine(amplitude: Double, n: Int = 1600): ShortArray =
        ShortArray(n) { (amplitude * sin(2 * PI * 440 * it / 16000.0)).toInt().toShort() }

    @Test
    fun fullScaleSquareWaveIsZeroDbfsAndSilenceIsTheFloor() {
        val square = ShortArray(1000) { if (it % 2 == 0) 32767 else -32768 }
        assertEquals(0f, LoudnessMeter.dbfs(square), 0.01f)
        assertEquals(LoudnessMeter.SILENCE_DBFS, LoudnessMeter.dbfs(ShortArray(1000)), 1e-6f)
        assertEquals(LoudnessMeter.SILENCE_DBFS, LoudnessMeter.dbfs(ShortArray(0)), 1e-6f)
    }

    @Test
    fun aSineAtHalfScaleIsAboutMinusNineDbfs() {
        // RMS of a sine is amplitude / sqrt(2): 20·log10(0.5/√2) = -9.03 dB.
        assertEquals(-9.03f, LoudnessMeter.dbfs(sine(16384.0)), 0.1f)
    }

    @Test
    fun relativeDbIsDurationWeighted() {
        val meter = LoudnessMeter()
        // Slot 0: 3 s at -10 dB. Slot 1: 1 s at -30 dB. Session mean = (3·-10 + 1·-30)/4 = -15.
        meter.addSegment(0, -10f, 2000)
        meter.addSegment(0, -10f, 1000)
        meter.addSegment(1, -30f, 1000)
        assertEquals(-15f, meter.sessionMeanDb()!!, 1e-4f)
        assertEquals(5f, meter.relativeDb(0)!!, 1e-4f)
        assertEquals(-15f, meter.relativeDb(1)!!, 1e-4f)
        assertEquals(mapOf(0 to 5f, 1 to -15f), meter.relativeDbSnapshot())
    }

    @Test
    fun nothingIsReportedBeforeAnySpeechAndResetSlotRemovesItsWeight() {
        val meter = LoudnessMeter()
        assertNull(meter.sessionMeanDb())
        assertNull(meter.relativeDb(0))
        meter.addSegment(0, -10f, 1000)
        meter.addSegment(1, -20f, 1000)
        meter.resetSlot(1)
        assertEquals(-10f, meter.sessionMeanDb()!!, 1e-4f)
        assertEquals(0f, meter.relativeDb(0)!!, 1e-4f)
        assertNull(meter.relativeDb(1))
    }

    @Test
    fun zeroDurationOrNonFiniteSegmentsAreIgnored() {
        val meter = LoudnessMeter()
        meter.addSegment(0, -10f, 0)
        meter.addSegment(0, Float.NaN, 1000)
        assertNull(meter.sessionMeanDb())
    }
}
