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

/**
 * Output-accuracy regression test for the diarization pipeline (STATUS.md "What's NOT yet
 * verified" / DEVELOPMENT_PLAN.md §6): [PrivacyStorageAuditTest] only asserts the pipeline runs
 * and touches no disk, never that the resulting speaker assignments are actually correct.
 * [VadSileroParityTest] is the only prior true output-accuracy test, and it's VAD-only.
 *
 * Fixture: a 75s clip (230s-305s) of AMI meeting ES2002a's Mix-Headset stream, cut with
 * `research/scripts` tooling from real audio already vetted for this project's research harness
 * (see `research/data/ami/PROVENANCE.md`). Chosen because it's the best-balanced 75s, 3+-speaker
 * window found across the three downloaded AMI pilot meetings (all 4 AMI speakers present, most
 * balanced turn-taking) -- see the window-search that produced
 * `diarization_accuracy_fixture_reference.json`'s `speaker_proportion` values, computed straight
 * from AMI's own NXT-XML segment annotations (ami_labels.py's approach, ported by hand for this
 * one fixture rather than pulled in as a dependency).
 *
 * **Attribution (CC BY 4.0, required by license)**: this fixture and its reference JSON are
 * derived from The AMI Meeting Corpus (groups.inf.ed.ac.uk/ami/corpus/), University of Edinburgh
 * -- J. Carletta et al., "The AMI Meeting Corpus: A Pre-announcement," *Machine Learning for
 * Multimodal Interaction*, 2005. See `diarization_accuracy_fixture_ATTRIBUTION.md` right next to
 * the fixture in this module's assets for the full notice, kept alongside the binary itself (not
 * only in this comment) so it travels with the file if it's ever extracted independently.
 *
 * This runs the same real on-device pipeline as PrivacyStorageAuditTest (VadSilero ->
 * SegmentAccumulator -> SpeakerEmbedder -> OnlineClusterer -> SpeakerTimeAggregator) and scores
 * its output against the reference by best-matching found speaker slots to true AMI speakers
 * (maximizing summed proportion overlap over all possible pairings -- a simple purity-style
 * metric, not full DER: this pipeline's aggregator only exposes total duration per slot, not a
 * timestamped hypothesis, so a real DER/Hungarian-matching score isn't available on-device the
 * way `research/`'s Python harness computes it with simpleder).
 *
 * Tolerance was set empirically from a real run on 2026-09-04 (see the constants below), the same
 * "measure first, then assert" approach as DEVELOPMENT_PLAN.md §13's onnxruntime-android pin --
 * not a guessed number. Loose enough to not flake on ordinary clustering noise, tight enough that
 * a real regression (e.g. a threshold change that collapses everyone into one cluster, or a
 * broken embedder returning near-random vectors) fails it.
 */
@RunWith(AndroidJUnit4::class)
class DiarizationAccuracyTest {

    @Test
    fun clusteringOutputRoughlyMatchesAmiGroundTruth() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        val testContext = instrumentation.context

        val reference = JSONObject(
            testContext.assets.open(REFERENCE_ASSET).bufferedReader().use { it.readText() },
        )
        val proportions = reference.getJSONObject("speaker_proportion")
        val trueProportions = proportions.keys().asSequence().map { proportions.getDouble(it) }.toList()
        val numTrueSpeakers = reference.getInt("num_true_speakers")

        val wavBytes = testContext.assets.open(FIXTURE_ASSET).use { it.readBytes() }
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
        val clusterer = OnlineClusterer(expectedSpeakers = numTrueSpeakers)
        val aggregator = SpeakerTimeAggregator()
        val sessionClusterer = SessionClusterer(expectedSpeakers = numTrueSpeakers)
        val embedder = SpeakerEmbedder(appContext)
        var segmentsWithEmbeddings = 0
        try {
            for (i in 0 until numFrames) {
                val frame = samples.copyOfRange(i * frameSize.value, (i + 1) * frameSize.value)
                val isSpeech = vad.isSpeech(frame)
                val segment = accumulator.acceptFrame(frame, isSpeech) ?: continue
                val embedding = embedder.embed(segment, SAMPLE_RATE_HZ) ?: continue
                val slot = clusterer.assign(embedding)
                val durationMs = segment.size * 1000L / SAMPLE_RATE_HZ
                aggregator.addSegment(slot, durationMs)
                sessionClusterer.add(embedding, durationMs, slot)
                segmentsWithEmbeddings++
            }
        } finally {
            vad.close()
            embedder.release()
        }

        assertTrue(
            "expected at least one segment to reach the embedder+clusterer over this 75s AMI " +
                "fixture; got $segmentsWithEmbeddings",
            segmentsWithEmbeddings > 0,
        )

        val allDurationsMs = aggregator.speakerDurationsMs.value
        assertTrue("expected some accumulated speaker time", allDurationsMs.isNotEmpty())

        // Score what the app would actually put on screen, not every slot the clusterer holds:
        // MainActivity hides anything under this much accumulated speech and renormalises the
        // percentages over the rest (DEVELOPMENT_PLAN.md §17). Counting raw slots would fail this
        // test for a sliver of noise the user never sees, and pass it for a badly-wrong split that
        // happens to have the right number of rows.
        val durationsMs = allDurationsMs.filterValues { it >= AudioCaptureService.EVICTABLE_SLOT_DURATION_MS }
        assertTrue("expected at least one speaker above the display threshold", durationsMs.isNotEmpty())

        val totalMs = durationsMs.values.sum().coerceAtLeast(1L)
        val foundProportions = durationsMs.values.map { it.toDouble() / totalMs }

        val overlap = bestMatchOverlap(foundProportions, trueProportions)
        android.util.Log.i(
            "DiarizationAccuracyTest",
            "all=$allDurationsMs displayed=$durationsMs foundProportions=$foundProportions " +
                "trueProportions=$trueProportions overlap=$overlap",
        )

        assertTrue(
            "expected between $MIN_FOUND_SPEAKERS and ${numTrueSpeakers + PRIOR_OVERSHOOT_TOLERANCE} " +
                "displayed speaker slots (true count $numTrueSpeakers), got ${durationsMs.size} " +
                "(all slots: ${allDurationsMs.size}) -- either everything collapsed into too few " +
                "clusters or something is over-fragmenting",
            durationsMs.size in MIN_FOUND_SPEAKERS..(numTrueSpeakers + PRIOR_OVERSHOOT_TOLERANCE),
        )
        assertTrue(
            "expected best-matched speaker-proportion overlap >= $MIN_OVERLAP against AMI ground " +
                "truth, got %.3f (found proportions $foundProportions, true proportions $trueProportions)"
                    .format(overlap),
            overlap >= MIN_OVERLAP,
        )

        // The same real segments, re-clustered as a whole session (DEVELOPMENT_PLAN.md §29.4 W2,
        // and §30.9 for why it is no longer the shipped default). This used to assert that
        // re-clustering was not materially worse than the incremental pass -- and on 2026-09-09 it
        // failed, correctly: with the new embedding model re-clustering scored 0.811 against the
        // incremental pass's 0.915 on this fixture. That failure is what prompted
        // `research/scripts/compare_reclustering_windows.py`, which found the same thing across 20
        // sessions at the group sizes this app targets, and
        // `AudioCaptureService.RECLUSTER_WHOLE_SESSION` is false as a result.
        //
        // So the assertion changed shape rather than being loosened: what is defended now is that
        // the re-clusterer still runs and still produces a usable, non-degenerate answer on real
        // audio (it remains a supported option, and wins on eight-speaker sessions), while the
        // *shipped* path is the incremental one asserted above. Restoring the old comparison is the
        // right move if RECLUSTER_WHOLE_SESSION is ever flipped back.
        val reclustered = sessionClusterer.recluster(rechooseK = true)
            .filterValues { it >= AudioCaptureService.EVICTABLE_SLOT_DURATION_MS }
        assertTrue("expected the re-clusterer to produce speakers too", reclustered.isNotEmpty())
        val reclusteredTotal = reclustered.values.sum().coerceAtLeast(1L)
        val reclusteredOverlap = bestMatchOverlap(
            reclustered.values.map { it.toDouble() / reclusteredTotal },
            trueProportions,
        )
        android.util.Log.i(
            "DiarizationAccuracyTest",
            "reclustered=$reclustered overlap=$reclusteredOverlap (incremental was $overlap)",
        )
        assertTrue(
            "expected whole-session re-clustering to still produce a non-degenerate answer on real " +
                "audio (at least $MIN_FOUND_SPEAKERS speakers and better than chance): got " +
                "${reclustered.size} speakers, overlap %.3f (incremental %.3f)"
                    .format(reclusteredOverlap, overlap),
            reclustered.size >= MIN_FOUND_SPEAKERS && reclusteredOverlap >= MIN_OVERLAP,
        )
    }

    /**
     * Best 1:1 matching between [found] and [truth] proportion vectors (padded to equal length
     * with zeros so unmatched entries on either side contribute no overlap), maximizing the sum
     * of `min(found[i], truth[j])` over the pairing. Brute-force over all permutations, fine for
     * the small speaker counts (<=8) this app supports.
     */
    private fun bestMatchOverlap(found: List<Double>, truth: List<Double>): Double {
        val n = maxOf(found.size, truth.size)
        val a = found + List(n - found.size) { 0.0 }
        val b = truth + List(n - truth.size) { 0.0 }
        var best = 0.0
        permutations((0 until n).toList()) { perm ->
            val score = a.indices.sumOf { i -> minOf(a[i], b[perm[i]]) }
            if (score > best) best = score
        }
        return best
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
        val shorts = ShortArray((bytes.size - headerSize) / 2)
        for (i in shorts.indices) {
            shorts[i] = buffer.short
        }
        return shorts
    }

    private companion object {
        const val SAMPLE_RATE_HZ = 16000
        const val FIXTURE_ASSET = "diarization_accuracy_fixture.wav"
        const val REFERENCE_ASSET = "diarization_accuracy_fixture_reference.json"
        const val MIN_FOUND_SPEAKERS = 2

        // Since DEVELOPMENT_PLAN.md §29.4 W2 the speaker count is a prior, not a cap, so the
        // clusterer is *allowed* to find more speakers than were expected when a voice is clearly
        // distinct -- an upper bound of exactly the true count would now fail for correct
        // behaviour. One is the documented, measured overshoot: research/results/
        // speaker_count_prior.md and composed_sessions.md both show the shipped margin (0.15)
        // landing about one speaker above the truth on average once the display filter is applied.
        // Kept deliberately tight at +1 rather than loosened until green -- two or more extra
        // displayed speakers on a 75s 4-person clip would be a real regression, not noise.
        const val PRIOR_OVERSHOOT_TOLERANCE = 1


        // Empirically measured, not guessed (DEVELOPMENT_PLAN.md §13's "measure first" approach):
        // a real run on the emulator (API 36) on 2026-09-04 found all 4 speaker slots and scored
        // overlap=0.731 against AMI ground truth (found proportions [0.471, 0.034, 0.104, 0.391]
        // vs. true [0.134, 0.274, 0.304, 0.289] -- imperfect but clearly not random). 0.55 leaves
        // ~18 points of margin for ordinary clustering/floating-point noise across devices while
        // still catching a real regression: e.g. everyone collapsing into one cluster scores at
        // most the largest true speaker's own share here (0.304), well under this bar.
        //
        // Re-measured 2026-09-07 on the same emulator after the speaker count became a prior
        // (§29.4 W2): **overlap improved to 0.893**, with 5 raw slots of which 4 cleared the
        // display threshold -- i.e. exactly the true speaker count is shown, and the extra slot is
        // a 1.3s sliver the UI hides. Threshold deliberately left at 0.55 rather than ratcheted up
        // to just under the new number: this test exists to catch collapse/fragmentation
        // regressions across devices, not to freeze one emulator's exact score.
        //
        // Re-measured again 2026-09-09 after the embedding-model swap (§30.9): **0.915**, still 4
        // displayed speakers for a true 4. Left at 0.55 for the same reason.
        const val MIN_OVERLAP = 0.55
    }
}
