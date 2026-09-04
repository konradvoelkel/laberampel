package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentAccumulatorTest {

    private val sampleRate = 16000
    private val frameSize = 512

    private fun frame(value: Short = 1): ShortArray = ShortArray(frameSize) { value }

    @Test
    fun shortSpeechRunBelowMinIsDiscardedOnSilence() {
        val acc = SegmentAccumulator(sampleRate, frameSize)
        // A couple of frames of speech, well under MIN_SEGMENT_S (0.3s = 4800 samples).
        assertNull(acc.acceptFrame(frame(), isSpeech = true))
        assertNull(acc.acceptFrame(frame(), isSpeech = true))
        // Speech ends -- too short to emit.
        assertNull(acc.acceptFrame(frame(), isSpeech = false))
    }

    @Test
    fun speechRunAboveMinButBelowMaxEmittedWholeOnSilence() {
        val acc = SegmentAccumulator(sampleRate, frameSize)
        val minFrames = (SegmentAccumulator.MIN_SEGMENT_S * sampleRate / frameSize).toInt() + 1
        repeat(minFrames) { assertNull(acc.acceptFrame(frame(), isSpeech = true)) }

        val segment = acc.acceptFrame(frame(), isSpeech = false)
        assertTrue(segment != null)
        assertEquals(minFrames * frameSize, segment!!.size)
    }

    @Test
    fun longSpeechRunForceFlushesAtMaxSegmentDuration() {
        val acc = SegmentAccumulator(sampleRate, frameSize)
        val maxSamples = (SegmentAccumulator.MAX_SEGMENT_S * sampleRate).toInt()
        val framesToMax = maxSamples / frameSize + 1 // ceil, guarantees crossing the threshold

        var emitted: ShortArray? = null
        for (i in 0 until framesToMax) {
            val result = acc.acceptFrame(frame(), isSpeech = true)
            if (result != null) {
                emitted = result
                break
            }
        }

        assertTrue("expected a forced flush before framesToMax frames", emitted != null)
        // Flush happens on the first frame whose append makes writeIndex >= maxSamples, so the
        // emitted size can overshoot maxSamples by up to one frame -- never less than maxSamples,
        // never a full frame more.
        assertTrue(emitted!!.size >= maxSamples)
        assertTrue(emitted.size < maxSamples + frameSize)
    }

    @Test
    fun bufferResetsAfterFlushAndCanEmitAnotherSegment() {
        val acc = SegmentAccumulator(sampleRate, frameSize)
        val minFrames = (SegmentAccumulator.MIN_SEGMENT_S * sampleRate / frameSize).toInt() + 1

        repeat(minFrames) { acc.acceptFrame(frame(), isSpeech = true) }
        val first = acc.acceptFrame(frame(), isSpeech = false)
        assertTrue(first != null)

        // Nothing buffered right after a flush -- silence frames are no-ops.
        assertNull(acc.acceptFrame(frame(), isSpeech = false))

        repeat(minFrames) { acc.acceptFrame(frame(), isSpeech = true) }
        val second = acc.acceptFrame(frame(), isSpeech = false)
        assertTrue(second != null)
        assertEquals(first!!.size, second!!.size)
    }

    @Test
    fun noSegmentWhileOnlySilence() {
        val acc = SegmentAccumulator(sampleRate, frameSize)
        repeat(10) { assertNull(acc.acceptFrame(frame(), isSpeech = false)) }
    }
}
