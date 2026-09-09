package com.example.laberampel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.konovalov.vad.silero.VadSilero
import com.konovalov.vad.silero.config.FrameSize
import com.konovalov.vad.silero.config.Mode
import com.konovalov.vad.silero.config.SampleRate
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min

/**
 * The last open piece of DEVELOPMENT_PLAN.md §29.4 W0.5: an on-device accuracy test at the group
 * size the product is actually for, asserting **per-speaker share error** -- the number the app
 * puts on screen -- rather than a proxy for it.
 *
 * [DiarizationAccuracyTest] has scored a 75 s *four*-speaker AMI clip since 2026-09-04 with a
 * purity-style proportion-overlap metric, which cannot tell "the right amount of time attributed
 * to the right person" from "the right set of percentages attached to the wrong people". This test
 * matches found slots to true speakers by **time overlap** (the same criterion DER and
 * `research/src/laberampel_research/share_error.py` use, brute-forced over pairings since the app
 * caps speakers at 8) and then compares the percentages the UI would show.
 *
 * Fixture: a 120 s window of the composed session `mixed5` -- real utterances from five real AMI
 * participants, drawn from their individual close-talk headset channels across two meetings and
 * scheduled onto one timeline by `research/src/laberampel_research/compose_sessions.py` (§29.4
 * W0.2), so the ground truth is exact by construction rather than annotated. The window was chosen
 * by `research/scripts/make_composed_fixture.py` for balance: the five speakers hold 26/22/21/16/14
 * percent of it, so a collapse or a mis-assignment actually costs points.
 *
 * **Attribution (CC BY 4.0, required)**: derived from The AMI Meeting Corpus
 * (groups.inf.ed.ac.uk/ami/corpus/) -- J. Carletta et al., 2005. The full notice sits next to the
 * binary in `composed5_fixture_ATTRIBUTION.md`.
 *
 * This is a *close-talk* condition, like every composed session: it tests speaker discrimination
 * at five people, not far-field capture. Far-field lives in the research harness's AISHELL-4 and
 * LibriCSS sets (§30), which cannot run on a device.
 */
@RunWith(AndroidJUnit4::class)
class ComposedSessionShareErrorTest {

    private data class Attributed(val slot: Int, val startMs: Long, val endMs: Long)

    @Test
    fun displayedSharesAreCloseToGroundTruthForFiveSpeakers() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        val testContext = instrumentation.context

        val reference = JSONObject(
            testContext.assets.open(REFERENCE_ASSET).bufferedReader().use { it.readText() },
        )
        val numTrueSpeakers = reference.getInt("num_true_speakers")
        val trueSegments = reference.getJSONArray("segments").let { array ->
            (0 until array.length()).map { i ->
                val segment = array.getJSONObject(i)
                Triple(
                    segment.getString("speaker"),
                    (segment.getDouble("start_s") * 1000).toLong(),
                    (segment.getDouble("end_s") * 1000).toLong(),
                )
            }
        }

        val samples = parseCanonicalPcm16Wav(
            testContext.assets.open(FIXTURE_ASSET).use { it.readBytes() },
        )
        val attributed = runPipeline(appContext, samples, numTrueSpeakers)
        assertTrue("expected the pipeline to attribute some speech", attributed.isNotEmpty())

        // What the UI would show: slots under the display threshold are hidden and the remaining
        // percentages renormalised (MainActivity.MIN_DISPLAYED_DURATION_MS).
        val durationsBySlot = attributed.groupBy { it.slot }
            .mapValues { (_, segments) -> segments.sumOf { it.endMs - it.startMs } }
        val displayed = durationsBySlot.filterValues { it >= AudioCaptureService.EVICTABLE_SLOT_DURATION_MS }
        assertTrue("expected at least one speaker above the display threshold", displayed.isNotEmpty())

        val (meanError, worstError) = matchedShareError(
            attributed.filter { it.slot in displayed.keys },
            trueSegments,
        )
        android.util.Log.i(
            "ComposedShareError",
            "displayed=$displayed meanShareError=$meanError worstShareError=$worstError",
        )

        assertTrue(
            "expected $MIN_DISPLAYED_SPEAKERS..${numTrueSpeakers + PRIOR_OVERSHOOT_TOLERANCE} displayed " +
                "speakers for a true count of $numTrueSpeakers, got ${displayed.size} " +
                "(all slots: ${durationsBySlot.size})",
            displayed.size in MIN_DISPLAYED_SPEAKERS..(numTrueSpeakers + PRIOR_OVERSHOOT_TOLERANCE),
        )
        assertTrue(
            "expected mean per-speaker share error <= %.3f, got %.3f".format(MAX_MEAN_SHARE_ERROR, meanError),
            meanError <= MAX_MEAN_SHARE_ERROR,
        )
        assertTrue(
            "expected worst-speaker share error <= %.3f, got %.3f".format(MAX_WORST_SHARE_ERROR, worstError),
            worstError <= MAX_WORST_SHARE_ERROR,
        )
    }

    /**
     * The real capture pipeline, minus the microphone: VadSilero -> SegmentAccumulator ->
     * SpeakerEmbedder -> OnlineClusterer, keeping each segment's position on the timeline so the
     * result can be matched to ground truth by overlap. [SpeakerTimeAggregator] deliberately only
     * tracks totals per slot, which is all the UI needs but not enough to score identity.
     */
    private fun runPipeline(
        appContext: android.content.Context,
        samples: ShortArray,
        expectedSpeakers: Int,
    ): List<Attributed> {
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
        val clusterer = OnlineClusterer(expectedSpeakers = expectedSpeakers)
        val embedder = SpeakerEmbedder(appContext)
        val attributed = mutableListOf<Attributed>()
        try {
            for (i in 0 until numFrames) {
                val frame = samples.copyOfRange(i * frameSize.value, (i + 1) * frameSize.value)
                val segment = accumulator.acceptFrame(frame, vad.isSpeech(frame)) ?: continue
                val embedding = embedder.embed(segment, SAMPLE_RATE_HZ) ?: continue
                val endMs = (i + 1).toLong() * frameSize.value * 1000L / SAMPLE_RATE_HZ
                val startMs = endMs - segment.size * 1000L / SAMPLE_RATE_HZ
                attributed += Attributed(clusterer.assign(embedding), startMs, endMs)
            }
        } finally {
            vad.close()
            embedder.release()
        }
        return attributed
    }

    /**
     * Mirrors `share_error.matched_share_error`: match slots to true speakers so that total time
     * overlap is maximised, then report the mean and worst absolute difference between the shares.
     * A true speaker nobody matched loses their whole share; an extra slot counts its own share as
     * error. Returns fractions, not percentages.
     */
    private fun matchedShareError(
        hypothesis: List<Attributed>,
        reference: List<Triple<String, Long, Long>>,
    ): Pair<Double, Double> {
        val slots = hypothesis.map { it.slot }.distinct().sorted()
        val speakers = reference.map { it.first }.distinct().sorted()
        val overlap = Array(slots.size) { DoubleArray(speakers.size) }
        for (segment in hypothesis) {
            val row = slots.indexOf(segment.slot)
            for ((speaker, start, end) in reference) {
                val shared = min(segment.endMs, end) - maxOf(segment.startMs, start)
                if (shared > 0) overlap[row][speakers.indexOf(speaker)] += shared.toDouble()
            }
        }

        val hypTotal = slots.map { slot ->
            hypothesis.filter { it.slot == slot }.sumOf { it.endMs - it.startMs }.toDouble()
        }
        val refTotal = speakers.map { speaker ->
            reference.filter { it.first == speaker }.sumOf { it.third - it.second }.toDouble()
        }
        val hypSum = hypTotal.sum().coerceAtLeast(1.0)
        val refSum = refTotal.sum().coerceAtLeast(1.0)

        val size = maxOf(slots.size, speakers.size)
        var bestScore = -1.0
        var bestPairing: List<Int> = emptyList()
        permutations((0 until size).toList()) { perm ->
            var score = 0.0
            for (row in slots.indices) {
                val column = perm[row]
                if (column < speakers.size) score += overlap[row][column]
            }
            if (score > bestScore) {
                bestScore = score
                bestPairing = perm
            }
        }

        val errors = refTotal.map { it / refSum }.toMutableList() // unmatched: the whole share missed
        val extra = mutableListOf<Double>()
        for (row in slots.indices) {
            val column = bestPairing[row]
            if (column < speakers.size) {
                errors[column] = abs(hypTotal[row] / hypSum - refTotal[column] / refSum)
            } else {
                extra += hypTotal[row] / hypSum
            }
        }
        return errors.average() to (errors + extra).max()
    }

    private fun permutations(elements: List<Int>, onEach: (List<Int>) -> Unit) {
        fun go(remaining: List<Int>, acc: List<Int>) {
            if (remaining.isEmpty()) {
                onEach(acc)
                return
            }
            for (i in remaining.indices) {
                go(remaining.toMutableList().also { it.removeAt(i) }, acc + remaining[i])
            }
        }
        go(elements, emptyList())
    }

    /** Skips the standard 44-byte canonical PCM16 mono WAV header used by the fixture file. */
    private fun parseCanonicalPcm16Wav(bytes: ByteArray): ShortArray {
        val headerSize = 44
        val buffer = ByteBuffer.wrap(bytes, headerSize, bytes.size - headerSize)
            .order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray((bytes.size - headerSize) / 2) { buffer.short }
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 16000
        const val FIXTURE_ASSET = "composed5_fixture.wav"
        const val REFERENCE_ASSET = "composed5_fixture_reference.json"

        // A five-person conversation that shows fewer than three speakers has failed at the thing
        // the app exists to do, whatever its share error says.
        const val MIN_DISPLAYED_SPEAKERS = 3

        // Same reasoning as DiarizationAccuracyTest's: since §29.4 W2 the count is a prior, so
        // finding one clearly-distinct extra voice is correct behaviour, not a regression.
        const val PRIOR_OVERSHOOT_TOLERANCE = 1

        // Measured first, then asserted (DEVELOPMENT_PLAN.md §13's approach). A real run on the
        // API 36 emulator: **5 displayed speakers for a true 5, mean share error 5.4 pp, worst
        // 6.9 pp** with the ERes2Net model (2026-09-09's swap, §30.9); it was 6.4 / 8.0 pp with
        // TitaNet-small the day before, on the same fixture -- comfortably in the same range as the research harness's
        // 3.6-4.9 pp on full-length 5-7 speaker sessions (research/results/external_corpora.md),
        // and a fair bit harder, since one mis-clustered turn moves the number several points on
        // a 120 s clip. The bars sit a few points above that so ordinary clustering noise across
        // devices does not flake, while a collapse (everyone into one row) or a gross
        // mis-attribution still fails: with these true shares, collapsing scores about 21 pp mean.
        const val MAX_MEAN_SHARE_ERROR = 0.10
        const val MAX_WORST_SHARE_ERROR = 0.15
    }
}
