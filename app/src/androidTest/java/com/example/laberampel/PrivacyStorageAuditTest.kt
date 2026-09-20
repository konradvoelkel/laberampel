package com.example.laberampel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.konovalov.vad.silero.VadSilero
import com.konovalov.vad.silero.config.FrameSize
import com.konovalov.vad.silero.config.Mode
import com.konovalov.vad.silero.config.SampleRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Phase 4 privacy audit (DEVELOPMENT_PLAN.md §5, second bullet): runs the *real* production
 * pipeline -- VadSilero -> SegmentAccumulator -> SpeakerEmbedder -> OnlineClusterer ->
 * SpeakerTimeAggregator, the same classes AudioCaptureService wires together, not a mock -- over
 * a bundled speech fixture, and asserts that none of the app's own private storage directories
 * gained a new file or a file that grew, in a full snapshot diff.
 *
 * This also exercises whether ONNX Runtime (used by both VadSilero and SpeakerEmbedder) or
 * sherpa-onnx's asset-based model loading (SpeakerEmbedder loads straight from
 * context.assets, never copying to a File first -- see SpeakerEmbedder.kt) write anything to
 * disk as a side effect of running inference, which is the concrete risk called out in §5
 * ("some inference runtimes memory-map or cache intermediate tensors").
 */
@RunWith(AndroidJUnit4::class)
class PrivacyStorageAuditTest {

    @Test
    fun fullPipelineRunLeavesNoNewOrGrowingFilesOnDisk() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        val testContext = instrumentation.context

        val watchedDirs = listOfNotNull(
            appContext.filesDir,
            appContext.cacheDir,
            appContext.noBackupFilesDir,
            appContext.getExternalFilesDir(null),
            appContext.externalCacheDir,
        )
        val before = snapshot(watchedDirs)

        val wavBytes = testContext.assets.open("vad_parity_fixture.wav").use { it.readBytes() }
        val samples = parseCanonicalPcm16Wav(wavBytes)
        val frameSize = FrameSize.FRAME_SIZE_512
        val numFrames = samples.size / frameSize.value

        val vad = VadSilero(
            appContext,
            SampleRate.SAMPLE_RATE_16K,
            frameSize,
            Mode.NORMAL,
            speechDurationMs = 50,
            silenceDurationMs = 300,
        )
        val accumulator = SegmentAccumulator(SAMPLE_RATE_HZ, frameSize.value)
        val clusterer = OnlineClusterer(expectedSpeakers = 3)
        val aggregator = SpeakerTimeAggregator()
        val embedder = SpeakerEmbedder(appContext)
        var segmentsWithEmbeddings = 0
        try {
            for (i in 0 until numFrames) {
                val frame = samples.copyOfRange(i * frameSize.value, (i + 1) * frameSize.value)
                val isSpeech = vad.isSpeech(frame)
                val segment = accumulator.acceptFrame(frame, isSpeech) ?: continue
                val embedding = embedder.embed(segment, SAMPLE_RATE_HZ) ?: continue
                val slot = clusterer.assign(embedding)
                aggregator.addSegment(slot, segment.size * 1000L / SAMPLE_RATE_HZ)
                segmentsWithEmbeddings++
            }
        } finally {
            vad.close()
            embedder.release()
        }

        // If nothing ever made it through the full pipeline, the "no new files" assertion below
        // would be trivially true without having actually exercised VAD, embedding extraction,
        // and clustering -- so require real work happened first.
        assertTrue(
            "expected at least one segment to reach the embedder+clusterer over this 20s speech " +
                "fixture; got $segmentsWithEmbeddings -- the audit below wouldn't be meaningful " +
                "otherwise",
            segmentsWithEmbeddings > 0,
        )
        assertTrue("expected some accumulated speaker time", aggregator.speakerDurationsMs.value.isNotEmpty())

        val after = snapshot(watchedDirs)
        val newFiles = after.keys - before.keys
        val grownFiles = after.keys.intersect(before.keys).filter { after.getValue(it) > before.getValue(it) }

        assertTrue(
            "expected no new files in private storage after a full pipeline run, found: $newFiles",
            newFiles.isEmpty(),
        )
        assertTrue(
            "expected no existing file to grow after a full pipeline run, found: $grownFiles",
            grownFiles.isEmpty(),
        )
    }

    /**
     * Session-only enrolment (DEVELOPMENT_PLAN.md §34.4) seeds the clusterer the way
     * AudioCaptureService does at Start: the seed is the mean of chunk embeddings from a few
     * seconds of one voice, the clusterer is seeded with it before any session audio, and the
     * rest of the fixture runs through the seeded pipeline. The enrolment step and the seeded
     * session must leave storage exactly as they found it -- the seed lives in memory only.
     */
    @Test
    fun enrolmentSeededPipelineRunLeavesNoNewOrGrowingFilesOnDisk() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        val testContext = instrumentation.context

        val watchedDirs = listOfNotNull(
            appContext.filesDir,
            appContext.cacheDir,
            appContext.noBackupFilesDir,
            appContext.getExternalFilesDir(null),
            appContext.externalCacheDir,
        )
        val before = snapshot(watchedDirs)

        val wavBytes = testContext.assets.open("vad_parity_fixture.wav").use { it.readBytes() }
        val samples = parseCanonicalPcm16Wav(wavBytes)
        val frameSize = FrameSize.FRAME_SIZE_512
        val numFrames = samples.size / frameSize.value
        val frameMs = frameSize.value * 1000L / SAMPLE_RATE_HZ

        // Enrolment: the first EnrolmentRecorder.TARGET_SPEECH_MS of VAD speech, chunked and
        // embedded exactly as the recorder does it (same VAD, same accumulator, same embedder).
        val vad = VadSilero(appContext, SampleRate.SAMPLE_RATE_16K, frameSize, Mode.NORMAL,
            speechDurationMs = 50, silenceDurationMs = 300)
        val embedder = SpeakerEmbedder(appContext)
        var seed: FloatArray? = null
        var framesConsumed = 0
        var segmentsAfterSeeding = 0
        try {
            val enrolAccumulator = SegmentAccumulator(SAMPLE_RATE_HZ, frameSize.value)
            val chunks = mutableListOf<FloatArray>()
            var speechMs = 0L
            while (framesConsumed < numFrames && speechMs < EnrolmentRecorder.TARGET_SPEECH_MS) {
                val frame = samples.copyOfRange(framesConsumed * frameSize.value, (framesConsumed + 1) * frameSize.value)
                framesConsumed++
                val isSpeech = vad.isSpeech(frame)
                if (isSpeech) speechMs += frameMs
                enrolAccumulator.acceptFrame(frame, isSpeech)?.let { seg -> embedder.embed(seg, SAMPLE_RATE_HZ)?.let(chunks::add) }
            }
            enrolAccumulator.acceptFrame(ShortArray(frameSize.value), false)?.let { seg -> embedder.embed(seg, SAMPLE_RATE_HZ)?.let(chunks::add) }
            assertTrue("enrolment produced no chunk embeddings from the fixture", chunks.isNotEmpty())
            seed = EnrolmentRecorder.meanEmbedding(chunks)

            // The session, seeded first with the enrolment seed (count 1, adapting as a running
            // mean -- AudioCaptureService.startCapture), then run over the rest of the fixture.
            val packed = AudioCaptureService.packEnrolmentSeeds(listOf(seed))
            val seeds = AudioCaptureService.unpackEnrolmentSeeds(packed, seed.size)
            val clusterer = OnlineClusterer(expectedSpeakers = 3)
            val seededCount = clusterer.seed(seeds)
            assertEquals(1, seededCount)
            val aggregator = SpeakerTimeAggregator()
            val turns = TurnTracker()
            val loudness = LoudnessMeter()
            val accumulator = SegmentAccumulator(SAMPLE_RATE_HZ, frameSize.value)
            var now = 0L
            while (framesConsumed < numFrames) {
                val frame = samples.copyOfRange(framesConsumed * frameSize.value, (framesConsumed + 1) * frameSize.value)
                framesConsumed++
                now += frameMs
                val isSpeech = vad.isSpeech(frame)
                val segment = accumulator.acceptFrame(frame, isSpeech) ?: continue
                val embedding = embedder.embed(segment, SAMPLE_RATE_HZ) ?: continue
                val slot = clusterer.assign(embedding, AudioCaptureService.findEvictableSlot(
                    clusterer.numSpeakersFound, aggregator.speakerDurationsMs.value, seededSlots = setOf(0)))
                val durationMs = segment.size * 1000L / SAMPLE_RATE_HZ
                aggregator.addSegment(slot, durationMs)
                turns.addSegment(slot, durationMs, now)
                loudness.addSegment(slot, LoudnessMeter.dbfs(segment), durationMs)
                segmentsAfterSeeding++
            }
        } finally {
            vad.close()
            embedder.release()
        }
        assertTrue("expected session segments after the enrolment step; got $segmentsAfterSeeding", segmentsAfterSeeding > 0)
        assertTrue(seed!!.all { it.isFinite() })

        val after = snapshot(watchedDirs)
        val newFiles = after.keys - before.keys
        val grownFiles = after.keys.intersect(before.keys).filter { after.getValue(it) > before.getValue(it) }
        assertTrue("expected no new files after enrolment + seeded session, found: $newFiles", newFiles.isEmpty())
        assertTrue("expected no existing file to grow after enrolment + seeded session, found: $grownFiles", grownFiles.isEmpty())
    }

    /** absolute file path -> size in bytes, across all watched roots. */
    private fun snapshot(roots: List<File>): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        for (root in roots) {
            if (!root.exists()) continue
            root.walkTopDown().filter { it.isFile }.forEach { file ->
                result[file.path] = file.length()
            }
        }
        return result
    }

    /** Skips the standard 44-byte canonical PCM16 mono WAV header used by the fixture file. */
    private fun parseCanonicalPcm16Wav(bytes: ByteArray): ShortArray {
        val headerSize = 44
        val buffer = ByteBuffer.wrap(bytes, headerSize, bytes.size - headerSize)
            .order(ByteOrder.LITTLE_ENDIAN)
        val shorts = ShortArray((bytes.size - headerSize) / 2)
        for (i in shorts.indices) {
            shorts[i] = buffer.short
        }
        return shorts
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 16000
    }
}
