package com.example.laberampel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Activity → service hop for enrolment seeds (§34.4) and the seed itself. */
class EnrolmentSeedsTest {

    @Test
    fun packAndUnpackRoundTripInTileOrder() {
        val seeds = listOf(floatArrayOf(1f, 2f, 3f), floatArrayOf(4f, 5f, 6f))
        val packed = AudioCaptureService.packEnrolmentSeeds(seeds)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f), packed, 0f)
        val unpacked = AudioCaptureService.unpackEnrolmentSeeds(packed, 3)
        assertEquals(2, unpacked.size)
        assertArrayEquals(seeds[0], unpacked[0], 0f)
        assertArrayEquals(seeds[1], unpacked[1], 0f)
    }

    @Test
    fun unpackRefusesMalformedInputAndCapsAtTheHardMaximum() {
        assertTrue(AudioCaptureService.unpackEnrolmentSeeds(null, 3).isEmpty())
        assertTrue(AudioCaptureService.unpackEnrolmentSeeds(floatArrayOf(1f, 2f), 3).isEmpty())
        assertTrue(AudioCaptureService.unpackEnrolmentSeeds(floatArrayOf(1f, 2f), 0).isEmpty())
        val nine = AudioCaptureService.packEnrolmentSeeds(List(9) { floatArrayOf(it.toFloat()) })
        assertEquals(OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS, AudioCaptureService.unpackEnrolmentSeeds(nine, 1).size)
    }

    @Test
    fun seedIsTheMeanOfTheChunkEmbeddings() {
        val mean = EnrolmentRecorder.meanEmbedding(listOf(floatArrayOf(1f, 0f), floatArrayOf(3f, 2f)))
        assertArrayEquals(floatArrayOf(2f, 1f), mean, 1e-6f)
    }

    @Test
    fun enrolledSlotsAreProtectedFromEvictionLikeRememberedOnes() {
        // AudioCaptureService passes 0 until enrolledSlotCount alongside the remembered slots.
        val slot = AudioCaptureService.findEvictableSlot(
            slotsInUse = 3,
            durations = mapOf(2 to 5000L),
            seededSlots = setOf(0, 1),
            thresholdMs = 2000L,
        )
        assertEquals(null, slot)
    }
}
