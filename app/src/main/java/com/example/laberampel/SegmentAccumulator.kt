package com.example.laberampel

/**
 * Streaming re-implementation of research/src/laberampel_research/diarize_baseline.py's
 * split_into_chunks. The Python version operates on a whole file's VAD intervals at once, so it
 * knows a speech run's total duration up front and can divide long runs into equal
 * SEGMENT_TARGET_S-sized pieces; this Kotlin version sees frames live and can't know a run's
 * total length in advance. Instead: a run is kept as one segment when it ends naturally (as long
 * as it's at least MIN_SEGMENT_S), and is force-flushed if it's still ongoing at MAX_SEGMENT_S
 * (accumulation then continues for the remainder of the run, which may itself hit MAX_SEGMENT_S
 * again). Same intent as the batch version -- nothing shorter than MIN_SEGMENT_S kept, nothing
 * longer than MAX_SEGMENT_S emitted, target around SEGMENT_TARGET_S for a typical turn -- not
 * byte-identical chunk boundaries. See DEVELOPMENT_PLAN.md §4 Phase 2 for why an exact port
 * wasn't possible here.
 *
 * Not thread-safe; call `acceptFrame` from a single coroutine, matching AudioCaptureService's
 * existing capture loop.
 */
class SegmentAccumulator(sampleRate: Int, frameSize: Int) {

    private val maxSamples = (MAX_SEGMENT_S * sampleRate).toInt()
    private val minSamples = (MIN_SEGMENT_S * sampleRate).toInt()

    // Sized with headroom for one frame past maxSamples so a single acceptFrame call can never
    // need to truncate or drop part of a frame while deciding whether to flush.
    private val buffer = ShortArray(maxSamples + frameSize)
    private var writeIndex = 0

    /**
     * Feed one frame's samples and the VAD's decision for it. Returns a completed segment's
     * samples if this call emitted one (the internal buffer is reset afterward), else null.
     */
    fun acceptFrame(frame: ShortArray, isSpeech: Boolean): ShortArray? {
        if (isSpeech) {
            System.arraycopy(frame, 0, buffer, writeIndex, frame.size)
            writeIndex += frame.size
            return if (writeIndex >= maxSamples) flush() else null
        }
        if (writeIndex == 0) return null
        return if (writeIndex >= minSamples) flush() else discard()
    }

    private fun flush(): ShortArray {
        val result = buffer.copyOfRange(0, writeIndex)
        writeIndex = 0
        return result
    }

    private fun discard(): ShortArray? {
        writeIndex = 0
        return null
    }

    companion object {
        // DEVELOPMENT_PLAN.md §28 is the consolidated cross-reference for these bounds and the
        // other diarization/slot tunables -- §17's sweep already found these three are dominated
        // by the max-speakers-vs-true-count dynamic, not an independent lever; read §28 before
        // retuning in isolation.
        const val MAX_SEGMENT_S = 2.0
        const val SEGMENT_TARGET_S = 1.5 // documents intent; not a separate trigger here, see class doc
        const val MIN_SEGMENT_S = 0.3
    }
}
