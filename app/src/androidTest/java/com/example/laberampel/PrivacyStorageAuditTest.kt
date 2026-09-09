package com.example.laberampel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.konovalov.vad.silero.VadSilero
import com.konovalov.vad.silero.config.FrameSize
import com.konovalov.vad.silero.config.Mode
import com.konovalov.vad.silero.config.SampleRate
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
