package com.example.laberampel

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig

/**
 * Wraps sherpa-onnx's SpeakerEmbeddingExtractor for the TitaNet-small model. See
 * app/THIRD_PARTY_PROVENANCE.md for exactly what's vendored and why: this reuses the same
 * feature-extraction code path already validated in
 * research/src/laberampel_research/titanet_embedding.py, rather than hand-rolling NeMo's
 * mel-filterbank preprocessing in Kotlin (candidate B's c0 bug is the concrete example of how
 * that goes wrong silently -- see research/README.md "Candidate B").
 */
class TitaNetEmbedder(context: Context) {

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
     * @return the 192-dim embedding, or null if the segment is too short for the model to
     *   produce one (mirrors the research TitaNetEmbedder.embed None case).
     */
    fun embed(samples: ShortArray, sampleRate: Int): FloatArray? {
        val floatSamples = FloatArray(samples.size) { samples[it] / 32768.0f }
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(floatSamples, sampleRate)
            stream.inputFinished()
            if (!extractor.isReady(stream)) return null
            return extractor.compute(stream)
        } finally {
            stream.release()
        }
    }

    fun release() {
        extractor.release()
    }

    companion object {
        const val MODEL_ASSET_NAME = "nemo_en_titanet_small.onnx"
    }
}
