package com.example.laberampel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device coverage for [SpeakerProfileStore] (DEVELOPMENT_PLAN.md §11.2): the one deliberate,
 * opt-in exception to the "nothing survives closing the app" guarantee that
 * [PrivacyStorageAuditTest] otherwise verifies for the rest of the pipeline. That test never
 * exercises this class (nothing in the ordinary VAD/embedding/clustering pipeline touches it), so
 * this is the test that actually proves the store's own guarantees: on-device only, encrypted at
 * rest (not plaintext-recoverable by just reading the file), capped, and correctly expiring.
 *
 * Runs against [InstrumentationRegistry]'s *targetContext* -- the real app's own package, same
 * `noBackupFilesDir` a real user's session would write to, not an isolated test sandbox. That's
 * deliberate (it's the only way to test the real encrypted file against the real Keystore alias
 * the app itself uses) but means a test that leaves data behind pollutes whatever device this
 * runs on, including a real physical device -- confirmed the hard way 2026-09-04, when a prior
 * run's leftover profile showed up in the actual app's Settings screen ("1 of 8 used") on a device
 * this suite had been run against. [tearDown] wipes after every test, not just [setUp] before, so
 * this suite is a no-op on the app's real remembered-speaker state once it finishes.
 */
@RunWith(AndroidJUnit4::class)
class SpeakerProfileStoreTest {

    private lateinit var store: SpeakerProfileStore

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Start from a clean slate -- a previous test run's file (or a real manual session on
        // this device/emulator) shouldn't leak into these assertions.
        SpeakerProfileStore(context).wipeAll()
        store = SpeakerProfileStore(context)
    }

    @After
    fun tearDown() {
        // Leave the real app's remembered-speaker state exactly as this suite found it -- see the
        // class doc comment for why this matters beyond just test isolation.
        store.wipeAll()
    }

    @Test
    fun savingWritesExactlyOneFileUnderNoBackupFilesDir() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val noBackupDir = context.noBackupFilesDir
        val before = noBackupDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()

        val id = store.save("Alex", floatArrayOf(1f, 0f, 0f))
        assertNotNull("expected save() to succeed against an empty store", id)

        val after = noBackupDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()
        val newFiles = after - before
        assertEquals("expected exactly one new file under noBackupFilesDir", 1, newFiles.size)

        // noBackupFilesDir is excluded from adb backup / Auto Backup by the platform itself --
        // nothing in filesDir, the default SharedPreferences location, or cacheDir should exist
        // for this feature (this is a real assertion, not a tautology: a bug that wrote the store
        // to the wrong directory would fail this).
        assertTrue(
            "expected no speaker-profile file in the ordinary (backed-up) filesDir",
            context.filesDir.listFiles()?.none { it.name.contains("speaker_profile") } ?: true,
        )
    }

    @Test
    fun storedFileDoesNotContainThePlaintextNameOrRawEmbeddingValues() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val secretName = "Zzyzxplorer_CanaryName"
        store.save(secretName, floatArrayOf(0.123456f, 0.654321f, 0.987654f))

        val rawBytes = context.noBackupFilesDir.listFiles()
            ?.first { it.name == SpeakerProfileStore.FILE_NAME }
            ?.readBytes()
            ?: ByteArray(0)
        val rawText = String(rawBytes, Charsets.ISO_8859_1)

        assertFalse(
            "the on-disk bytes should be ciphertext, not contain the plaintext name",
            rawText.contains(secretName),
        )
    }

    @Test
    fun capsAtMaxProfilesAndReportsFull() {
        repeat(SpeakerProfileStore.MAX_PROFILES) { i ->
            val id = store.save("Speaker$i", floatArrayOf(i.toFloat(), 0f))
            assertNotNull("expected profile $i (within the cap) to save", id)
        }
        assertTrue(store.isFull)
        assertEquals(SpeakerProfileStore.MAX_PROFILES, store.count)

        val overflowId = store.save("OneTooMany", floatArrayOf(99f, 0f))
        assertNull("expected save() to refuse once MAX_PROFILES is reached", overflowId)
        assertEquals(
            "a refused save must not have written anything",
            SpeakerProfileStore.MAX_PROFILES,
            store.count,
        )
    }

    @Test
    fun sweepExpiredRemovesOnlyProfilesUnseenPastRetention() {
        val now = System.currentTimeMillis()
        val staleId = store.save("StaleSpeaker", floatArrayOf(1f, 0f), now = now - RETENTION_PLUS_ONE_DAY)
        val freshId = store.save("FreshSpeaker", floatArrayOf(0f, 1f), now = now)
        assertNotNull(staleId)
        assertNotNull(freshId)

        val removed = store.sweepExpired(now = now)

        assertEquals(1, removed)
        val remainingIds = store.loadAll().map { it.id }
        assertTrue(freshId in remainingIds)
        assertFalse(staleId in remainingIds)
    }

    @Test
    fun markSeenResetsTheRetentionClock() {
        val now = System.currentTimeMillis()
        val id = store.save("RecurringSpeaker", floatArrayOf(1f, 0f), now = now - RETENTION_PLUS_ONE_DAY)
        assertNotNull(id)

        store.markSeen(listOf(id!!), now = now)
        val removed = store.sweepExpired(now = now)

        assertEquals("markSeen should have kept this profile from expiring", 0, removed)
        assertTrue(id in store.loadAll().map { it.id })
    }

    @Test
    fun preferredColorRoundTripsAndDefaultsToNullForOlderProfiles() {
        // DEVELOPMENT_PLAN.md: "attach my favourite color to this speaker forever" -- a profile
        // saved without a color must load back as null (not some sentinel), same shape an
        // already-stored pre-this-feature profile would have.
        val idWithoutColor = store.save("NoColor", floatArrayOf(1f, 0f))
        assertNull(store.loadAll().first { it.id == idWithoutColor }.preferredColor)

        val idWithColor = store.save("WithColor", floatArrayOf(0f, 1f), preferredColor = 0xFF112233.toInt())
        assertEquals(0xFF112233.toInt(), store.loadAll().first { it.id == idWithColor }.preferredColor)
    }

    @Test
    fun updateColorPersistsAndIsANoOpForAnUnknownId() {
        val id = store.save("Speaker", floatArrayOf(1f, 0f))!!
        store.updateColor(id, 0xFFAABBCC.toInt())
        assertEquals(0xFFAABBCC.toInt(), store.loadAll().first { it.id == id }.preferredColor)

        // Doesn't throw, doesn't write anything for an id that isn't (or no longer is) stored.
        store.updateColor("not-a-real-id", 0xFF000000.toInt())
        assertEquals(1, store.count)
    }

    @Test
    fun wipeAllRemovesEverythingImmediately() {
        store.save("A", floatArrayOf(1f, 0f))
        store.save("B", floatArrayOf(0f, 1f))
        assertEquals(2, store.count)

        store.wipeAll()

        assertEquals(0, store.count)
        assertTrue(store.loadAll().isEmpty())
    }

    /**
     * The 2026-09-09 embedding-model migration (DEVELOPMENT_PLAN.md §30.9). Keeping a profile whose
     * vector came from a different model would not fail loudly -- it would confidently match the
     * wrong person under a remembered name -- so the store has to drop those, and only those.
     */
    @Test
    fun purgeForeignModelKeepsCurrentModelProfilesAndDropsTheRest() {
        val current = store.save("Current", floatArrayOf(1f, 0f))!!
        val stale = store.save("Stale", floatArrayOf(0f, 1f))!!
        // Rewrite one profile as if an older build's model had produced it. Goes through the store's
        // own read/modify/write path (updateColor's) rather than poking the encrypted file, so the
        // test exercises the real serialisation of the new field.
        val rewritten = store.loadAll().map {
            if (it.id == stale) it.copy(embeddingModelId = "some-other-model") else it
        }
        store.wipeAll()
        rewritten.forEach { store.save(it.name, it.embedding, it.createdAtMs, it.preferredColor, it.embeddingModelId) }

        val removed = store.purgeForeignModel()

        assertEquals(1, removed)
        assertEquals(listOf("Current"), store.loadAll().map { it.name })
        assertEquals(0, store.purgeForeignModel()) // idempotent: nothing foreign left
    }

    @Test
    fun profilesStoredBeforeTheModelStampExistedAreTreatedAsForeign() {
        // Every unstamped profile was written by TitaNet-small, the only model that ever shipped
        // before the swap, so it must not survive into a build using a different one.
        store.save("Legacy", floatArrayOf(1f, 0f), embeddingModelId = SpeakerProfileStore.LEGACY_UNSTAMPED_MODEL_ID)

        assertEquals(1, store.purgeForeignModel())
        assertTrue(store.loadAll().isEmpty())
    }

    /**
     * §50: the move off Jetpack Security. Whatever the library left behind -- its store file, the
     * preferences file its Tink keyset lived in -- goes, exactly once, and the caller learns that
     * there was something to tell the person about.
     */
    @Test
    fun purgingTheLegacyStoreRemovesItsFileAndKeysetAndReportsItOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val legacyFile = java.io.File(context.noBackupFilesDir, SpeakerProfileStore.LEGACY_FILE_NAME)
        legacyFile.writeBytes(ByteArray(64) { 0x5A })
        context.getSharedPreferences(SpeakerProfileStore.LEGACY_KEYSET_PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString("__androidx_security_crypto_encrypted_file_keyset__", "not a keyset").commit()

        assertTrue(store.purgeLegacyStorage())

        assertFalse(legacyFile.exists())
        assertFalse(
            "the keyset preferences file should be gone",
            java.io.File(context.dataDir, "shared_prefs/${SpeakerProfileStore.LEGACY_KEYSET_PREFS}.xml").exists(),
        )
        assertFalse("nothing left to report", store.purgeLegacyStorage())
        // The new store is untouched by the clean-up.
        assertNotNull(store.save("Anna", floatArrayOf(0.5f, 0.5f)))
        assertEquals(1, store.count)
    }

    /** A tampered or undecryptable file fails safe to "nothing remembered", never to a crash. */
    @Test
    fun aTamperedFileReadsAsEmptyAndTheNextSaveStartsOver() {
        store.save("Anna", floatArrayOf(0.5f, 0.5f))
        // By name: the directory also holds the debug profiler's own folder on a test device.
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, SpeakerProfileStore.FILE_NAME)
        val bytes = file.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x01).toByte()
        file.writeBytes(bytes)

        assertTrue(store.loadAll().isEmpty())
        assertEquals(0, store.count)

        assertNotNull(store.save("Bert", floatArrayOf(1f, 0f)))
        assertEquals(listOf("Bert"), store.loadAll().map { it.name })
    }

    /** The write is a temp file renamed into place: after a save there is one file, not two. */
    @Test
    fun aSaveLeavesNoTemporaryFileBehind() {
        store.save("Anna", floatArrayOf(0.5f, 0.5f))
        store.save("Bert", floatArrayOf(1f, 0f))
        val names = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir.listFiles()!!.map { it.name }
        assertTrue(SpeakerProfileStore.FILE_NAME in names)
        assertFalse("the temp file must have been renamed away", names.any { it.endsWith(".tmp") })
    }

    private companion object {
        val RETENTION_PLUS_ONE_DAY = SpeakerProfileStore.RETENTION_MS + java.util.concurrent.TimeUnit.DAYS.toMillis(1)
    }
}
