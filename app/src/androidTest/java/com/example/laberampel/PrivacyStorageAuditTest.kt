package com.example.laberampel

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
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
 *
 * Since DEVELOPMENT_PLAN.md §33.1 / §36 the audit also watches the shared MediaStore
 * collections. "No INTERNET permission" proves nothing can leave over the network, but on API
 * 29+ an app needs *no* permission to insert its own files into the shared Music, Recordings or
 * Downloads collections, where any other app with media access can read them. The app's own code
 * has no such call; the check exists for the dependencies, which the audit runs for real. The
 * query is permission-free for the same reason: without media permissions MediaStore returns
 * exactly the rows this app contributed, which is precisely the set that must stay empty.
 */
@RunWith(AndroidJUnit4::class)
class PrivacyStorageAuditTest {

    @Test
    fun fullPipelineRunLeavesNoNewOrGrowingFilesOnDisk() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        val testContext = instrumentation.context

        val watchedDirs = watchedRoots(appContext)
        val before = snapshot(watchedDirs)
        val mediaBefore = mediaStoreCounts(appContext)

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
        assertNoDatabaseAppeared(watchedDirs)
        assertMediaStoreUnchanged(mediaBefore, mediaStoreCounts(appContext))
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

        val watchedDirs = watchedRoots(appContext)
        val before = snapshot(watchedDirs)
        val mediaBefore = mediaStoreCounts(appContext)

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
        assertTrue(seed.all { it.isFinite() })

        val after = snapshot(watchedDirs)
        val newFiles = after.keys - before.keys
        val grownFiles = after.keys.intersect(before.keys).filter { after.getValue(it) > before.getValue(it) }
        assertTrue("expected no new files after enrolment + seeded session, found: $newFiles", newFiles.isEmpty())
        assertTrue("expected no existing file to grow after enrolment + seeded session, found: $grownFiles", grownFiles.isEmpty())
        assertNoDatabaseAppeared(watchedDirs)
        assertMediaStoreUnchanged(mediaBefore, mediaStoreCounts(appContext))
    }

    /**
     * Proves both file detectors are live, the way [mediaStoreAuditDetectsARowThisAppInserts] does
     * for MediaStore: a file that starts with SQLite's header is planted in `databases/`, a
     * directory the audit did not look at before DEVELOPMENT_PLAN.md §58, and both the snapshot
     * diff and the database scan have to see it. Then it is deleted and both have to be clean.
     */
    @Test
    fun fileAuditDetectsADatabaseOutsideTheOldWatchList() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val roots = watchedRoots(appContext)
        val before = snapshot(roots)
        val databasesBefore = sqliteDatabasesIn(roots)
        val dir = File(appContext.dataDir, "databases").apply { mkdirs() }
        val probe = File(dir, "laberampel_privacy_audit_probe.db")
        try {
            probe.writeBytes(SQLITE_HEADER + ByteArray(84))
            assertTrue("the snapshot did not see the probe in databases/", probe.path in snapshot(roots).keys - before.keys)
            assertEquals(
                "the database scan did not see the probe",
                databasesBefore + probe.path,
                sqliteDatabasesIn(roots),
            )
        } finally {
            probe.delete()
        }
        assertEquals(before.keys, snapshot(roots).keys)
        assertEquals(databasesBefore, sqliteDatabasesIn(roots))
    }

    /**
     * Every directory this app can write to without asking anyone (§58): the whole private data
     * directory -- `files`, `cache`, `no_backup`, and also `databases`, `shared_prefs` and any
     * `app_*` directory a library makes for itself, which the first version of this audit did not
     * watch -- its device-protected twin, and the app's directory on external storage with both
     * `files` and `cache` under it. A library chooses where it writes; the audit must not.
     */
    private fun watchedRoots(appContext: Context): List<File> = listOfNotNull(
        appContext.dataDir,
        appContext.createDeviceProtectedStorageContext().dataDir,
        appContext.getExternalFilesDir(null)?.parentFile,
        appContext.obbDir,
    )

    /**
     * The absolute half of the audit (§58). The snapshot diff sees what appears *during* the run,
     * but a library can start writing before the test's first line: a ContentProvider runs at
     * process start, and `OrtEnvironment` is a process-wide singleton an earlier test may already
     * have created. So this asks a question that needs no "before": the app itself keeps no
     * SQLite database anywhere (profiles are AES-GCM files, settings are SharedPreferences), so
     * any file with SQLite's header is somebody else's store. The one exception is WebView, whose
     * own profile directory holds several once the rationale page has been opened in this process.
     */
    private fun sqliteDatabasesIn(roots: List<File>): Set<String> = roots
        .filter { it.exists() }
        .flatMap { root -> root.walkTopDown().filter { it.isFile && hasSqliteHeader(it) }.map { it.path }.toList() }
        .filterNot { path -> WEBVIEW_OWNED.any { it in path } }
        .toSet()

    private fun hasSqliteHeader(file: File): Boolean = try {
        file.inputStream().use { input ->
            val head = ByteArray(SQLITE_HEADER.size)
            input.read(head) == head.size && head.contentEquals(SQLITE_HEADER)
        }
    } catch (_: java.io.IOException) {
        false
    }

    private fun assertNoDatabaseAppeared(roots: List<File>) {
        val databases = sqliteDatabasesIn(roots)
        assertTrue(
            "expected no SQLite database in the app's storage (the app keeps none, so one here is " +
                "a dependency's store -- §58), found: $databases",
            databases.isEmpty(),
        )
    }

    /**
     * The MediaStore side of the audit (§36): row counts this app can see in each shared
     * collection. Without a media permission (this app requests none, §31.4) those rows are the
     * ones this app itself inserted, so the count must be identical before and after a pipeline
     * run. `Files` is the union collection and catches anything the typed ones would not.
     */
    private fun mediaStoreCounts(context: Context): Map<String, Int> =
        MEDIA_COLLECTIONS.mapValues { (_, uri) -> countRows(context, uri) }

    /**
     * Counts rows including pending and trashed ones: MediaStore hides those from a plain query
     * (API 30+), and a dependency that stages a file as pending would otherwise stay invisible
     * to this audit. API 29 has no query argument for it and uses the (since deprecated) URI flag.
     */
    private fun countRows(context: Context, uri: Uri): Int {
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val args = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            context.contentResolver.query(uri, projection, args, null)
        } else {
            @Suppress("DEPRECATION")
            context.contentResolver.query(MediaStore.setIncludePending(uri), projection, null, null, null)
        }
        return cursor?.use { it.count } ?: 0
    }

    private fun assertMediaStoreUnchanged(before: Map<String, Int>, after: Map<String, Int>) {
        assertEquals(
            "expected the app's rows in the shared MediaStore collections to be unchanged by a " +
                "pipeline run (nothing may be handed to shared storage, §33.1); before=$before after=$after",
            before,
            after,
        )
    }

    /**
     * Proves the MediaStore count is a real detector and not a constant zero: inserts one pending
     * row into Downloads under the app's own identity (never visible to other apps while pending,
     * never given content), sees the count rise, deletes it, sees it fall back. Without this, the
     * audit above could pass on a device whose MediaStore query silently returns nothing.
     */
    @Test
    fun mediaStoreAuditDetectsARowThisAppInserts() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = appContext.contentResolver
        val before = mediaStoreCounts(appContext)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "laberampel_privacy_audit_probe.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        assertTrue("could not insert the probe row (needed to validate the detector)", uri != null)
        try {
            val during = mediaStoreCounts(appContext)
            assertTrue(
                "the MediaStore audit did not see the probe row: before=$before during=$during",
                during.getValue("downloads") == before.getValue("downloads") + 1 &&
                    during.getValue("files") == before.getValue("files") + 1,
            )
        } finally {
            resolver.delete(uri!!, null, null)
        }
        assertMediaStoreUnchanged(before, mediaStoreCounts(appContext))
    }

    /** absolute file path -> size in bytes, across all watched roots. */
    private fun snapshot(roots: List<File>): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        for (root in roots) {
            if (!root.exists()) continue
            root.walkTopDown().filter { it.isFile && it.path !in benignFiles(root) }.forEach { file ->
                result[file.path] = file.length()
            }
        }
        return result
    }

    /**
     * The one file the audit knows and lets pass (§58): `files/profileInstalled`, the 24-byte
     * marker androidx.profileinstaller writes a few seconds after the first launch of an install
     * to note that the baseline profile was handled. It holds no data of the user's, and when it
     * lands is a matter of timing -- inside this test when the suite runs alone on a fresh
     * install, before it otherwise -- so without this entry the audit is red or green by luck.
     */
    private fun benignFiles(root: File): Set<String> = setOf(File(root, "files/profileInstalled").path)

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

        /** The first 16 bytes of every SQLite 3 database file. */
        val SQLITE_HEADER: ByteArray = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /** WebView's own profile and cache directories under the data directory. */
        val WEBVIEW_OWNED = listOf("/app_webview/", "/cache/WebView/")

        val MEDIA_COLLECTIONS: Map<String, Uri> = mapOf(
            "audio" to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            "downloads" to MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "files" to MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
        )
    }
}
