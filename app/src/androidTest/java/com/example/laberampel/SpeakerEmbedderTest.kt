package com.example.laberampel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sin

/**
 * Guards the two contracts [SpeakerEmbedder] has to hold for [OnlineClusterer] to be safe, both of
 * which changed meaning with the 2026-09-09 embedding-model swap (DEVELOPMENT_PLAN.md §30.9).
 *
 * The interesting one is the second. TitaNet-small refused a too-short segment through
 * `isReady`; ERes2Net instead returns a vector of NaNs. That is not a cosmetic difference: a
 * single NaN embedding reaching the clusterer makes every cosine comparison NaN, the best-match
 * search then falls to slot 0, and every later speaker in the session collapses into it. The
 * research harness's own test caught this in Python before the app ever ran it, and this is the
 * on-device half of the same check.
 */
@RunWith(AndroidJUnit4::class)
class SpeakerEmbedderTest {

    @Test
    fun embedsANormalSegmentIntoAFiniteVector() {
        val embedder = SpeakerEmbedder(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val embedding = embedder.embed(tone(seconds = 2.0), SAMPLE_RATE_HZ)

            assertNotNull("a 2 s segment must produce an embedding", embedding)
            assertEquals(embedder.dim, embedding!!.size)
            assertTrue("embedding must be finite", embedding.all { it.isFinite() })
            assertTrue("embedding must not be all zeros", embedding.any { it != 0f })
        } finally {
            embedder.release()
        }
    }

    @Test
    fun refusesASegmentTooShortToEmbedRatherThanReturningNaNs() {
        val embedder = SpeakerEmbedder(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertNull(
                "a 10 ms segment must be refused: the model returns NaNs for it, and a NaN " +
                    "embedding would collapse every speaker into one slot",
                embedder.embed(tone(seconds = 0.01), SAMPLE_RATE_HZ),
            )
        } finally {
            embedder.release()
        }
    }

    private fun tone(seconds: Double): ShortArray {
        val samples = (seconds * SAMPLE_RATE_HZ).toInt()
        return ShortArray(samples) { i ->
            (sin(2.0 * Math.PI * 200.0 * i / SAMPLE_RATE_HZ) * 8000).toInt().toShort()
        }
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 16000
    }
}
