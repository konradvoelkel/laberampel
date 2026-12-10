package com.example.laberampel

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.konovalov.vad.silero.VadSilero
import com.konovalov.vad.silero.config.FrameSize
import com.konovalov.vad.silero.config.Mode
import com.konovalov.vad.silero.config.SampleRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Session-only enrolment, "say your name" (DEVELOPMENT_PLAN.md §34.4). Records from the same
 * microphone path as a session, gates it with the same Silero VAD, cuts it into the same ≤ 2 s
 * segments with [SegmentAccumulator] and embeds each with the same [SpeakerEmbedder], until
 * [TARGET_SPEECH_MS] of VAD speech has accumulated or [MAX_WALL_MS] has passed, whichever first.
 * The seed is the mean of the chunk embeddings.
 *
 * The result lives in the caller's memory ([EnrolmentSession]) and nowhere else: not in a file,
 * not in saved instance state (which the platform may write to disk), not in the profile store.
 * [PrivacyStorageAuditTest] runs this exact seeding path and checks that nothing appears on disk.
 *
 * One recording at a time; the embedder is created per call and released afterwards, so no second
 * copy of the model sits in memory while a session runs.
 */
/** What the ViewModel needs from a recorder (§49): one recording, progress callbacks, a seed or null. */
interface EnrolmentRecording {
    suspend fun record(onProgress: ((speechMs: Long) -> Unit)? = null): EnrolmentRecorder.Result?
}

class EnrolmentRecorder(private val context: Context) : EnrolmentRecording {

    class Result(val seed: FloatArray, val speechMs: Long, val chunks: Int)

    /**
     * Records and returns the seed, or null when nothing usable was heard (no speech, or the
     * microphone could not be opened). Runs on [Dispatchers.IO]; [onProgress] is called from
     * there with the speech collected so far, so callers hop to the main thread themselves.
     */
    override suspend fun record(onProgress: ((speechMs: Long) -> Unit)?): Result? = withContext(Dispatchers.IO) {
        val frameSize = FrameSize.FRAME_SIZE_512
        val frameMs = frameSize.value * 1000L / SAMPLE_RATE_HZ
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return@withContext null
        val bufferBytes = maxOf(minBuffer, frameSize.value * 2 * 4)
        val record = openRecord(AppSettings(context).audioSource, bufferBytes)
            ?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            ?: openRecord(MediaRecorder.AudioSource.MIC, bufferBytes)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "could not open the microphone for enrolment")
            return@withContext null
        }

        val vad = VadSilero(context, SampleRate.SAMPLE_RATE_16K, frameSize, Mode.NORMAL,
            speechDurationMs = SPEECH_DURATION_MS, silenceDurationMs = SILENCE_DURATION_MS)
        val accumulator = SegmentAccumulator(SAMPLE_RATE_HZ, frameSize.value)
        val embedder = SpeakerEmbedder(context)
        val embeddings = mutableListOf<FloatArray>()
        var speechMs = 0L
        try {
            record.startRecording()
            val frame = ShortArray(frameSize.value)
            val startedAt = System.currentTimeMillis()
            while (speechMs < TARGET_SPEECH_MS && System.currentTimeMillis() - startedAt < MAX_WALL_MS) {
                coroutineContext.ensureActive()
                val read = record.read(frame, 0, frame.size)
                if (read != frame.size) continue
                val isSpeech = vad.isSpeech(frame)
                if (isSpeech) {
                    speechMs += frameMs
                    onProgress?.invoke(speechMs)
                }
                accumulator.acceptFrame(frame, isSpeech)?.let { segment ->
                    embedder.embed(segment, SAMPLE_RATE_HZ)?.let { embeddings.add(it) }
                }
            }
            // Flush whatever speech run was still open when the target was reached: a non-speech
            // frame makes the accumulator emit it if it is long enough to embed.
            accumulator.acceptFrame(ShortArray(frameSize.value), false)?.let { segment ->
                embedder.embed(segment, SAMPLE_RATE_HZ)?.let { embeddings.add(it) }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "microphone permission missing during enrolment", e)
            return@withContext null
        } finally {
            // A stop that throws changes nothing: release follows.
            try {
                record.stop()
            } catch (_: Exception) {
            }
            record.release()
            vad.close()
            embedder.release()
        }
        if (embeddings.isEmpty()) return@withContext null
        Result(meanEmbedding(embeddings), speechMs, embeddings.size)
    }

    private fun openRecord(source: Int, bufferBytes: Int): AudioRecord? = try {
        AudioRecord(source, SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
    } catch (e: SecurityException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        private const val TAG = "EnrolmentRecorder"
        const val SAMPLE_RATE_HZ = 16000

        /** §34.4's defaults until the harness measures the enrolment length (§34.9). */
        const val TARGET_SPEECH_MS = 3000L
        const val MAX_WALL_MS = 8000L

        // The session's own VAD parameters (AudioCaptureService), so enrolment hears what the
        // session will hear.
        private const val SPEECH_DURATION_MS = 50
        private const val SILENCE_DURATION_MS = 300

        /** Element-wise mean of equally-sized vectors -- the seed of §34.4. */
        fun meanEmbedding(embeddings: List<FloatArray>): FloatArray {
            require(embeddings.isNotEmpty())
            val dim = embeddings.first().size
            val mean = FloatArray(dim)
            for (e in embeddings) {
                require(e.size == dim)
                for (i in 0 until dim) mean[i] += e[i]
            }
            for (i in 0 until dim) mean[i] /= embeddings.size
            return mean
        }
    }
}

/**
 * Where enrolment seeds and tile names live between the setup screen and Start, and across a
 * Stop → Start cycle (§34.4's lifetime: "same as names today"). A process-wide object rather than
 * saved instance state on purpose: the platform may write a saved-state Bundle to disk when it
 * kills a background process, and an embedding must never be written anywhere. Gone when the
 * process ends; cleared by the person through the tiles' clear action.
 */
object EnrolmentSession {
    val seeds = mutableMapOf<Int, FloatArray>()
    val names = mutableMapOf<Int, String>()

    fun clearTile(tile: Int) {
        seeds.remove(tile)
        names.remove(tile)
    }

    fun clearAll() {
        seeds.clear()
        names.clear()
    }
}
