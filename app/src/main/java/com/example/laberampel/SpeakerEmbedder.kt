package com.example.laberampel

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig

/**
 * Wraps sherpa-onnx's SpeakerEmbeddingExtractor for the bundled speaker-embedding model. See
 * app/THIRD_PARTY_PROVENANCE.md for exactly what's vendored and why: this reuses the same
 * feature-extraction code path already validated in
 * research/src/laberampel_research/titanet_embedding.py, rather than hand-rolling the model's
 * mel-filterbank preprocessing in Kotlin (candidate B's c0 bug is the concrete example of how
 * that goes wrong silently -- see research/README.md "Candidate B").
 *
 * **Which model, and why this one** (DEVELOPMENT_PLAN.md §30.9, and §27 Thread A before it): this
 * was `TitaNetEmbedder`, loading NeMo's TitaNet-small, until 2026-09-09. It now loads 3D-Speaker's
 * ERes2Net, measured better on both far-field corpora (LibriCSS 2.6 -> 1.5 pp mean per-speaker
 * share error, DER 0.222 -> 0.143) and better on all three corpora in the case that actually
 * happens -- nobody changing the speaker-count default -- while being 12 MB smaller than the model
 * it replaced. The class is no longer named after a model, because the next swap should not need a
 * rename to stay honest.
 *
 * The embedding dimension happens to be 192 for both models, which is a coincidence and not
 * something to rely on: [dim] is read from the model. What is *not* interchangeable is the
 * embeddings themselves -- vectors from two different models are not comparable at all, which is
 * why [SpeakerProfileStore] stamps every stored profile with [MODEL_ID] and discards profiles that
 * were written by a different model rather than silently matching people against noise.
 */
class SpeakerEmbedder(context: Context) {

    private val extractor = SpeakerEmbeddingExtractor(
        assetManager = context.assets,
        config = SpeakerEmbeddingExtractorConfig(
            model = MODEL_ASSET_NAME,
            numThreads = 1,
            debug = false,
            provider = "cpu",
        ),
    )

    val dim: Int get() = extractor.dim()

    /**
     * @param samples 16kHz mono int16 PCM.
     * @return the embedding, or null if the segment is unusable -- either too short for the model
     *   to produce one, or producing a non-finite vector (mirrors the research harness's own
     *   embed() None cases exactly).
     *
     * The non-finite check is not defensive boilerplate. TitaNet-small refused a too-short segment
     * outright; ERes2Net returns 192 NaNs for one instead, and a single NaN embedding reaching
     * [OnlineClusterer] is catastrophic rather than merely wrong: cosine similarity against it is
     * NaN, the "best match" search picks slot 0 by default, and every subsequent speaker collapses
     * into that slot for the rest of the session. The research harness's test caught this on the
     * 2026-09-09 model swap (DEVELOPMENT_PLAN.md §30.9); [SegmentAccumulator]'s minimum segment
     * length should mean it never happens, but "should" is how silent failures get shipped.
     */
    fun embed(samples: ShortArray, sampleRate: Int): FloatArray? {
        val floatSamples = FloatArray(samples.size) { samples[it] / 32768.0f }
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(floatSamples, sampleRate)
            stream.inputFinished()
            if (!extractor.isReady(stream)) return null
            val embedding = extractor.compute(stream)
            return if (embedding.all { it.isFinite() }) embedding else null
        } finally {
            stream.release()
        }
    }

    fun release() {
        extractor.release()
    }

    companion object {
        const val MODEL_ASSET_NAME = "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"

        /**
         * Identifies which model produced an embedding, stored alongside every remembered speaker
         * profile. Deliberately a short stable string rather than the asset filename: it is
         * written into an encrypted file on people's devices, and a filename is the kind of thing
         * that gets tidied up without anyone realising it is also a data format.
         */
        const val MODEL_ID = "eres2net-voxceleb-16k-v1"
    }
}
