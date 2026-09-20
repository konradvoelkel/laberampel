package com.example.laberampel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.konovalov.vad.silero.VadSilero
import com.konovalov.vad.silero.config.FrameSize
import com.konovalov.vad.silero.config.Mode
import com.konovalov.vad.silero.config.SampleRate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Continuous, lifecycle-safe capture backbone (Phase 1 of DEVELOPMENT_PLAN.md §4), now with
 * Phase 2's diarization pipeline wired in.
 *
 * Runs as a foreground service so it survives backgrounding/screen-off, per Android's
 * requirement for any sustained microphone use. Audio is read into a small bounded
 * [AudioRingBuffer] — never a file — and gated by Silero VAD for the live speech/silence
 * indicator. Speech frames also feed [SegmentAccumulator]; each completed segment goes through
 * [SpeakerEmbedder] → [OnlineClusterer] → [SpeakerTimeAggregator], the same VAD→embedding→
 * clustering→aggregation pipeline validated in `research/` (candidate C), ported 1:1 where
 * possible — see the Phase 2 plan in `DEVELOPMENT_PLAN.md` §4 for what's a direct port vs. new
 * streaming-specific code.
 */
class AudioCaptureService : Service() {

    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        fun getService(): AudioCaptureService = this@AudioCaptureService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val _isSpeechDetected = MutableStateFlow(false)
    val isSpeechDetected: StateFlow<Boolean> = _isSpeechDetected.asStateFlow()

    /** Whether the microphone is actually delivering usable audio right now
     * (DEVELOPMENT_PLAN.md §29.4 W4.2). Before this existed, both failure modes below were
     * silent: the UI kept saying "Listening -- silence" while nothing was being heard at all,
     * which is the worst possible answer for an app whose whole job is to measure who spoke. */
    enum class CaptureHealth {
        /** Reading frames normally. */
        OK,

        /** Android is feeding us silence because another app holds the mic, or the user is on a
         * call. Recoverable without restarting: the platform un-silences us when they release it. */
        SILENCED,

        /** `AudioRecord.read` returned an error often enough that the session was stopped. */
        FAILED,
    }

    private val _captureHealth = MutableStateFlow(CaptureHealth.OK)
    val captureHealth: StateFlow<CaptureHealth> = _captureHealth.asStateFlow()

    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    val speakerDurationsMs: StateFlow<Map<Int, Long>>
        get() = speakerTimeAggregator.speakerDurationsMs

    private val _currentSpeakerSlot = MutableStateFlow<Int?>(null)

    /** The slot the most recent completed speech segment was assigned to, or null while nobody is
     * speaking (DEVELOPMENT_PLAN.md §29.4 W3). Lets the UI point at who is talking *now*, which is
     * the one thing a table-top display can show that a list of totals cannot. Necessarily lags by
     * up to one segment: a speaker is only known once their segment is complete and embedded. */
    val currentSpeakerSlot: StateFlow<Int?> = _currentSpeakerSlot.asStateFlow()

    /**
     * Slots that look like they hold more than one person (DEVELOPMENT_PLAN.md §30.11,
     * [BlendedSlotDetector]). Advisory: nothing in the pipeline reacts to it, the UI just says so.
     *
     * A flag is never withdrawn during a session even if a later refresh would not raise it. A row
     * that blinks "might be two people" on and off would be worse than useless, and the thing it
     * reports -- that two voices were folded together earlier -- stays true about the totals on
     * screen even if the newest segments happen to look cleaner.
     */
    private val _blendedSlots = MutableStateFlow<Set<Int>>(emptySet())
    val blendedSlots: StateFlow<Set<Int>> = _blendedSlots.asStateFlow()

    private val _speakerCentroids = MutableStateFlow<Map<Int, FloatArray>>(emptyMap())

    /** Current running-mean embedding centroid per slot -- needed so a "remember this speaker"
     * tap (DEVELOPMENT_PLAN.md §11.2) has something to save; never persisted by this class. */
    val speakerCentroids: StateFlow<Map<Int, FloatArray>> = _speakerCentroids.asStateFlow()

    // Slot index -> remembered-profile id, for slots seeded from SpeakerProfileStore at capture
    // start (DEVELOPMENT_PLAN.md §11.2). Exposed so MainActivity knows which speaker rows are
    // "already remembered" (offer "forget", not the consent dialog again) and so this service can
    // mark a profile as seen (resetting its 5-day retention clock) when its slot gets real speech.
    private var seededProfileIdsBySlot: Map<Int, String> = emptyMap()
    val seededProfileIds: Map<Int, String> get() = seededProfileIdsBySlot

    // Same seeding as seededProfileIdsBySlot, but the full profile -- so MainActivity can restore
    // a remembered speaker's name and preferred color automatically when their voice is re-matched
    // in a new session, not just know that slot corresponds to *some* remembered profile.
    private var seededProfilesBySlot: Map<Int, SpeakerProfile> = emptyMap()
    val seededProfiles: Map<Int, SpeakerProfile> get() = seededProfilesBySlot

    private val seenProfileIdsThisSession = mutableSetOf<String>()

    /** Wall-clock time the running session's capture started, 0 when no session is running.
     * The Activity derives the elapsed-time display from this rather than from its own clock so a
     * recreated Activity (rotation, process restore) shows the real session age, not zero. */
    @Volatile
    var sessionStartedAtMs: Long = 0L
        private set

    private var captureJob: Job? = null
    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private var audioRecord: AudioRecord? = null
    private var ringBuffer: AudioRingBuffer? = null
    private var speakerEmbedder: SpeakerEmbedder? = null
    private lateinit var profileStore: SpeakerProfileStore

    // Held for the running session's lifetime so a live Settings change can reach it (see
    // updateClusteringThreshold below) -- null whenever no session is running.
    private var clusterer: OnlineClusterer? = null

    // Periodic whole-session re-clustering (DEVELOPMENT_PLAN.md §29.4 W2). Runs alongside, not
    // instead of, the incremental clusterer above: that one still answers "who is speaking right
    // now" instantly and still owns slot identity (so remembered speakers, eviction, names and
    // colours are untouched), while this one re-derives the *totals* every few seconds so an early
    // mistake stops being permanent.
    private var sessionClusterer: SessionClusterer? = null

    // Debug-build-only field-test logging (DEVELOPMENT_PLAN.md) -- BatteryThermalProfiler is a
    // no-op stub outside debug builds regardless of ENABLE_PROFILING/profilingEnabled below, so
    // this is never non-null in a release build.
    private var batteryThermalProfiler: BatteryThermalProfiler? = null

    // A stable instance (not recreated per session) so any StateFlow collector bound to
    // [speakerDurationsMs] keeps working across a stop/restart cycle -- see reset() calls below.
    private val speakerTimeAggregator = SpeakerTimeAggregator()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            },
        )

        if (captureJob == null) {
            val expectedSpeakers = intent?.getIntExtra(EXTRA_EXPECTED_SPEAKERS, DEFAULT_EXPECTED_SPEAKERS)
                ?: DEFAULT_EXPECTED_SPEAKERS
            val vadMode = intent?.getStringExtra(EXTRA_VAD_MODE)
                ?.let { runCatching { Mode.valueOf(it) }.getOrNull() }
                ?: AppSettings.DEFAULT_VAD_MODE
            val clusteringThreshold = intent?.getFloatExtra(
                EXTRA_CLUSTERING_THRESHOLD,
                AppSettings.DEFAULT_CLUSTERING_THRESHOLD,
            ) ?: AppSettings.DEFAULT_CLUSTERING_THRESHOLD
            startCapture(expectedSpeakers, vadMode, clusteringThreshold)
        }

        // Not restarted automatically by the system if killed — a listening session should
        // resume only from an explicit user tap, not silently reappear.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        stopCapture()
        serviceJob.cancel()
    }

    private fun startCapture(expectedSpeakers: Int, vadMode: Mode, clusteringThreshold: Float) {
        // Silero VAD only accepts fixed frame sizes per sample rate (512/1024/1536 @ 16kHz) —
        // the AudioRecord internal buffer just needs to be at least the platform minimum, sized
        // up a bit so reads keep pace without underrunning.
        val minBufferSizeBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSizeBytes <= 0) {
            Log.e(TAG, "AudioRecord.getMinBufferSize failed ($minBufferSizeBytes); not starting capture")
            stopSelf()
            return
        }
        val frameSize = FrameSize.FRAME_SIZE_512
        val recordBufferSizeBytes = maxOf(minBufferSizeBytes, frameSize.value * BYTES_PER_SAMPLE * 4)

        // VOICE_RECOGNITION (falling back to MIC if unsupported) rather than plain MIC: it
        // typically disables AGC/noise suppression, which matters for consistent loudness
        // features and, later, embeddings — see STATUS.md "Notable issues". Since §29.4 W1.4 the
        // source is a setting, so the three candidates can be compared in one room without three
        // builds; it is only *shown* in debug builds, and defaults to what always shipped.
        val configuredSource = AppSettings(this).audioSource
        val record = createAudioRecord(configuredSource, recordBufferSizeBytes)
            ?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            ?: createAudioRecord(MediaRecorder.AudioSource.MIC, recordBufferSizeBytes)
        Log.i(TAG, "capture source requested=$configuredSource")

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "Failed to initialize AudioRecord on any source")
            stopSelf()
            return
        }
        audioRecord = record
        ringBuffer = AudioRingBuffer(SAMPLE_RATE_HZ * RING_BUFFER_SECONDS)

        val vad = VadSilero(
            applicationContext,
            SampleRate.SAMPLE_RATE_16K,
            frameSize,
            vadMode,
            speechDurationMs = SPEECH_DURATION_MS,
            silenceDurationMs = SILENCE_DURATION_MS,
        )

        val segmentAccumulator = SegmentAccumulator(SAMPLE_RATE_HZ, frameSize.value)
        val activeClusterer = OnlineClusterer(expectedSpeakers = expectedSpeakers, similarityThreshold = clusteringThreshold)
        clusterer = activeClusterer
        val activeSessionClusterer = SessionClusterer(expectedSpeakers = expectedSpeakers)
        sessionClusterer = activeSessionClusterer
        speakerTimeAggregator.reset()
        val embedder = SpeakerEmbedder(applicationContext)
        speakerEmbedder = embedder

        // Seed the clusterer with remembered speakers (DEVELOPMENT_PLAN.md §11.2), most-recently-
        // seen first so a truncation (more stored profiles than this session's speaker cap) drops
        // the least-recently-seen ones. Slot indices 0 until seededCount then correspond 1:1, in
        // order, to this list -- OnlineClusterer.seed() only ever creates new slots in the order
        // given, before any real audio arrives.
        profileStore = SpeakerProfileStore(applicationContext)
        val rememberedProfiles = profileStore.loadAll().sortedByDescending { it.lastSeenAtMs }
        val seededCount = activeClusterer.seed(rememberedProfiles.map { it.embedding })
        seededProfileIdsBySlot = rememberedProfiles.take(seededCount)
            .mapIndexed { slot, profile -> slot to profile.id }
            .toMap()
        seededProfilesBySlot = rememberedProfiles.take(seededCount)
            .mapIndexed { slot, profile -> slot to profile }
            .toMap()
        seenProfileIdsThisSession.clear()
        _speakerCentroids.value = activeClusterer.currentCentroids()

        if (BuildConfig.ENABLE_PROFILING && AppSettings(applicationContext).profilingEnabled) {
            batteryThermalProfiler = BatteryThermalProfiler(applicationContext).also { it.start() }
        }

        record.startRecording()
        sessionStartedAtMs = System.currentTimeMillis()

        registerRecordingCallback(record)

        captureJob = serviceScope.launch {
            val frame = ShortArray(frameSize.value)
            var consecutiveReadErrors = 0
            var lastReclusterAtMs = System.currentTimeMillis()
        var lastBlendCheckAtMs = System.currentTimeMillis()
            var lastKChoiceAtMs = 0L
            try {
                while (isActive) {
                    val readSize = record.read(frame, 0, frame.size)
                    if (readSize < 0) {
                        // Previously this fell through and the loop span at full speed forever,
                        // burning battery while reporting nothing wrong. ERROR_DEAD_OBJECT in
                        // particular never recovers on its own -- the AudioRecord has to be
                        // rebuilt -- so failing loudly and stopping beats spinning silently.
                        consecutiveReadErrors++
                        Log.w(TAG, "AudioRecord.read returned $readSize ($consecutiveReadErrors in a row)")
                        if (shouldAbortCapture(readSize, consecutiveReadErrors)) {
                            _captureHealth.value = CaptureHealth.FAILED
                            _isSpeechDetected.value = false
                            break
                        }
                        continue
                    }
                    consecutiveReadErrors = 0
                    if (readSize > 0) {
                        ringBuffer?.write(frame, readSize)
                    }
                    // Only a full frame matches the shape Silero's model expects.
                    if (readSize == frame.size) {
                        val isSpeech = vad.isSpeech(frame)
                        _isSpeechDetected.value = isSpeech
                        if (!isSpeech) _currentSpeakerSlot.value = null

                        val segment = segmentAccumulator.acceptFrame(frame, isSpeech)
                        if (segment != null) {
                            val embedding = embedder.embed(segment, SAMPLE_RATE_HZ)
                            if (embedding != null) {
                                val evictableSlot = findEvictableSlot(activeClusterer.numSpeakersFound)
                                val speakerSlot = activeClusterer.assign(embedding, evictableSlot)
                                if (speakerSlot == evictableSlot) {
                                    speakerTimeAggregator.resetSlot(speakerSlot)
                                }
                                val durationMs = segment.size * 1000L / SAMPLE_RATE_HZ
                                speakerTimeAggregator.addSegment(speakerSlot, durationMs)
                                _currentSpeakerSlot.value = speakerSlot
                                activeSessionClusterer.add(embedding, durationMs, speakerSlot)

                                val now = System.currentTimeMillis()
                                if (now - lastBlendCheckAtMs >= BLEND_CHECK_INTERVAL_MS) {
                                    lastBlendCheckAtMs = now
                                    // Union, never replacement: see _blendedSlots' own comment.
                                    _blendedSlots.value = _blendedSlots.value + activeSessionClusterer.blendedSlots()
                                }
                                if (RECLUSTER_WHOLE_SESSION &&
                                    now - lastReclusterAtMs >= SessionClusterer.RECLUSTER_INTERVAL_MS
                                ) {
                                    val rechooseK = now - lastKChoiceAtMs >= SessionClusterer.RECHOOSE_K_INTERVAL_MS
                                    if (rechooseK) lastKChoiceAtMs = now
                                    lastReclusterAtMs = now
                                    speakerTimeAggregator.replaceAll(activeSessionClusterer.recluster(rechooseK))
                                }
                                _speakerCentroids.value = activeClusterer.currentCentroids()
                                seededProfileIdsBySlot[speakerSlot]?.let { seenProfileIdsThisSession.add(it) }
                            }
                        }
                    }
                }
            } finally {
                record.stop()
                record.release()
                vad.close()
                embedder.release()
            }
        }
    }

    /** Finds a slot eligible to be reclaimed from a noise/echo blip for a new voice (see
     * OnlineClusterer.assign's own doc comment) -- the single existing slot with the least
     * accumulated duration, excluding any slot seeded from a remembered profile
     * (DEVELOPMENT_PLAN.md §11.2: that person just hasn't spoken yet this session, not noise), and
     * only if that duration is still below [EVICTABLE_SLOT_DURATION_MS]. Returns null if every
     * slot already has a real amount of speech, or every low-duration slot is a protected seeded
     * one -- [OnlineClusterer.assign] then falls back to its original fold-into-nearest behavior.
     *
     * [slotsInUse] is the clusterer's *current* found-speaker count rather than a fixed cap: since
     * the user's speaker count became a prior instead of a ceiling (§29.4 W2), there is no
     * per-session cap to enumerate, and eviction only comes into play at the absolute
     * [OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS] limit anyway. */
    private fun findEvictableSlot(slotsInUse: Int): Int? = findEvictableSlot(
        slotsInUse,
        speakerTimeAggregator.speakerDurationsMs.value,
        seededProfileIdsBySlot.keys,
    )

    /** Watches whether the platform is silencing our own recording -- Android 10+ hands a
     * recording app all-zero audio (rather than an error) when something with higher priority,
     * typically a phone call or another recorder, takes the microphone. Without this the app
     * cannot tell "nobody is talking" from "we are being fed silence", and would happily report a
     * confident 0% for everyone. Matched to our own [AudioRecord] by session id, so another app's
     * recording state can't be mistaken for ours. */
    private fun registerRecordingCallback(record: AudioRecord) {
        val audioManager = getSystemService(AudioManager::class.java) ?: return
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                val ours = configs?.firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                val silenced = ours?.isClientSilenced == true
                // Never overwrite a terminal FAILED state with a merely-transient one.
                if (_captureHealth.value == CaptureHealth.FAILED) return
                _captureHealth.value = if (silenced) CaptureHealth.SILENCED else CaptureHealth.OK
                if (silenced) _isSpeechDetected.value = false
            }
        }
        recordingCallback = callback
        audioManager.registerAudioRecordingCallback(callback, null)
    }

    /** Pushes a Settings threshold change into the running session immediately
     * (DEVELOPMENT_PLAN.md: live-adjustable clustering threshold), rather than only taking effect
     * on the next session start. A no-op if no session is currently running. */
    fun updateClusteringThreshold(threshold: Float) {
        clusterer?.similarityThreshold = threshold.coerceIn(0f, 1f)
    }

    private fun createAudioRecord(source: Int, bufferSize: Int): AudioRecord? = try {
        AudioRecord(
            source,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
    } catch (e: SecurityException) {
        Log.e(TAG, "RECORD_AUDIO permission missing when opening AudioRecord", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "AudioRecord source $source unavailable: ${e.message}")
        null
    }

    private fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        sessionStartedAtMs = 0L
        // Dropping this releases the session's embeddings; nothing about them ever touched disk.
        sessionClusterer = null
        recordingCallback?.let { getSystemService(AudioManager::class.java)?.unregisterAudioRecordingCallback(it) }
        recordingCallback = null
        _captureHealth.value = CaptureHealth.OK
        clusterer = null
        batteryThermalProfiler?.stop()
        batteryThermalProfiler = null
        audioRecord = null
        ringBuffer = null
        speakerEmbedder = null
        _isSpeechDetected.value = false
        // Reset a matched remembered profile's 5-day retention clock (DEVELOPMENT_PLAN.md §11.2)
        // -- only for profiles whose slot actually got real speech this session, not every
        // profile that was merely seeded.
        if (::profileStore.isInitialized) {
            profileStore.markSeen(seenProfileIdsThisSession)
        }
        seededProfileIdsBySlot = emptyMap()
        seededProfilesBySlot = emptyMap()
        seenProfileIdsThisSession.clear()
        _speakerCentroids.value = emptyMap()
        _currentSpeakerSlot.value = null
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }

        // Tapping the notification brings the running session's screen forward
        // (DEVELOPMENT_PLAN.md §32; before this a tap did nothing at all). MainActivity is
        // singleTop, so this reuses the existing instance rather than stacking a second one.
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPendingIntent = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stopIntent = Intent(this, AudioCaptureService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            // A real alpha-only status-bar icon; the launcher mipmap this used to pass is
            // flattened to a grey blob by the status bar (§32).
            .setSmallIcon(R.drawable.ic_notification_24)
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.notification_stop_action), stopPendingIntent)
            .build()
    }

    companion object {
        private const val TAG = "AudioCaptureService"
        private const val CHANNEL_ID = "audio_capture"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.example.laberampel.action.STOP"
        const val EXTRA_EXPECTED_SPEAKERS = "com.example.laberampel.extra.EXPECTED_SPEAKERS"
        const val EXTRA_VAD_MODE = "com.example.laberampel.extra.VAD_MODE"
        const val EXTRA_CLUSTERING_THRESHOLD = "com.example.laberampel.extra.CLUSTERING_THRESHOLD"

        // DEVELOPMENT_PLAN.md §28 is the consolidated cross-reference for this and the other
        // diarization/slot tunables. This used to be the dominant variable in the "clusterer fills
        // whatever capacity it's given" pattern §28 documents -- as of §29.4 W2 it is a *prior*
        // the clusterer may overrule with enough evidence, not a hard ceiling, which is what
        // actually breaks that pattern (see OnlineClusterer's own doc comment).
        const val DEFAULT_EXPECTED_SPEAKERS = 3

        // A slot with less than this much accumulated speech is eligible to be reclaimed by a
        // new, clearly-different voice once every slot is full (DEVELOPMENT_PLAN.md §25) -- the
        // fix for a noise/echo blip permanently occupying a slot for the rest of the session.
        // Deliberately the same value as MainActivity.MIN_DISPLAYED_DURATION_MS (which references
        // this constant directly, not a separate literal): a slot below this threshold was never
        // shown as a row in the UI, so it could never have been tapped/renamed by the user either
        // -- reassigning it can't silently overwrite a name or color someone actually set. See
        // DEVELOPMENT_PLAN.md §28 for how this fits alongside the other diarization/slot tunables.
        /**
         * Whether whole-session re-clustering replaces the incremental assignment every few
         * seconds (DEVELOPMENT_PLAN.md §29.4 W2 shipped it; §30.9 turned it off).
         *
         * **Off since the 2026-09-09 embedding-model swap, on measurement.** W2's case for it was
         * built on TitaNet embeddings, where re-deriving the whole session fixed early mistakes.
         * With ERes2Net those early mistakes are largely not made, and re-clustering now *loses*
         * on the group sizes this app is for -- on AISHELL-4's real table-mic sessions with 5-7
         * people it is roughly twice as wrong as the incremental prior at every point in a session
         * (5.4 pp against 11.0 pp of mean per-speaker share error at the ten-minute mark), and it
         * is behind on ICSI too. It still wins clearly on LibriCSS's eight-speaker sessions
         * (4.0 pp -> 1.1 pp), so this is a default, not a deletion: [SessionClusterer] and its
         * tests stay, and the numbers are in `research/results/reclustering_windows.md`.
         *
         * Flipping this back is one line, and the owner may well want it back for larger groups
         * once there is a way to tell the two cases apart at runtime.
         */
        const val RECLUSTER_WHOLE_SESSION = false

        /**
         * How often the "is this row two people?" check runs (§30.11). Slower than the old
         * re-clustering cadence on purpose: it is advisory, a two-way split over one slot's
         * segments is not free, and nobody needs to be told within ten seconds -- the detector
         * needs at least [BlendedSlotDetector.MIN_SEGMENTS] segments in a slot before it will say
         * anything at all.
         */
        const val BLEND_CHECK_INTERVAL_MS = 20_000L

        const val EVICTABLE_SLOT_DURATION_MS = 2000L

        // Silero VAD requires 16kHz mono 16-bit PCM input (also what Phase 2's embedding models
        // are likely to want — see DEVELOPMENT_PLAN.md §3.1), not the 44.1kHz used previously.
        private const val SAMPLE_RATE_HZ = 16000
        private const val BYTES_PER_SAMPLE = 2
        private const val RING_BUFFER_SECONDS = 2

        // How many consecutive AudioRecord.read errors to tolerate before giving up on the
        // session (DEVELOPMENT_PLAN.md §29.4 W4.2). Deliberately not 1: a transient error during
        // a route change (headset plugged in, call ending) is recoverable and shouldn't kill an
        // hour-long session, while a genuinely broken record never recovers and shouldn't spin.
        private const val MAX_CONSECUTIVE_READ_ERRORS = 25

        // README-recommended Silero VAD parameters.
        private const val SPEECH_DURATION_MS = 50
        private const val SILENCE_DURATION_MS = 300

        /** Whether a read error should end the session, extracted as a pure function of its
         * inputs for the same reason [findEvictableSlot] was: it encodes a real judgement call
         * (tolerate transient errors, never spin on a permanent one) that deserves tests without
         * needing a running service and a real microphone. See [MAX_CONSECUTIVE_READ_ERRORS]. */
        internal fun shouldAbortCapture(
            readSize: Int,
            consecutiveReadErrors: Int,
            maxConsecutive: Int = MAX_CONSECUTIVE_READ_ERRORS,
        ): Boolean {
            if (readSize >= 0) return false
            // A dead AudioRecord never recovers -- the object has to be rebuilt -- so there's
            // nothing to be gained by retrying it even once.
            if (readSize == AudioRecord.ERROR_DEAD_OBJECT) return true
            return consecutiveReadErrors >= maxConsecutive
        }

        /** The actual slot-selection logic behind the instance-level [findEvictableSlot] --
         * pulled out as a pure function of its inputs (no [AudioCaptureService] state) so it's
         * unit-testable on its own, without needing a running service. See [OnlineClusterer]'s
         * `assign` doc comment and [EVICTABLE_SLOT_DURATION_MS] for what this is for. */
        internal fun findEvictableSlot(
            slotsInUse: Int,
            durations: Map<Int, Long>,
            seededSlots: Set<Int>,
            thresholdMs: Long = EVICTABLE_SLOT_DURATION_MS,
        ): Int? {
            val candidate = (0 until slotsInUse)
                .filter { it !in seededSlots }
                .minByOrNull { durations[it] ?: 0L }
                ?: return null
            return candidate.takeIf { (durations[it] ?: 0L) < thresholdMs }
        }
    }
}
