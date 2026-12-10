package com.example.laberampel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One remembered speaker (DEVELOPMENT_PLAN.md §11.2): a name plus a voice-embedding centroid.
 * [preferredColor] (ARGB, added 2026-09-05) is the "attach my favourite color to this speaker
 * forever" feature -- null for profiles saved before that existed, or for a speaker who was
 * remembered without ever picking a color, in which case display falls back to the ordinary
 * per-slot palette cycle same as any non-remembered speaker. */
data class SpeakerProfile(
    val id: String,
    val name: String,
    val embedding: FloatArray,
    val createdAtMs: Long,
    val lastSeenAtMs: Long,
    val preferredColor: Int? = null,
    /**
     * Which embedding model produced [embedding] (DEVELOPMENT_PLAN.md §30.9). Embeddings from two
     * different models are not comparable on any scale, so a profile written by one model is not
     * data the next model can use -- it is data that would confidently match the wrong person.
     * Defaults to the model this build ships, which is only correct for profiles being *written*;
     * profiles read back carry whatever was stored, and [SpeakerProfileStore.purgeForeignModel]
     * removes the ones that no longer apply.
     */
    val embeddingModelId: String = SpeakerEmbedder.MODEL_ID,
)

/**
 * On-device store for opted-in, cross-session speaker profiles (DEVELOPMENT_PLAN.md §11.2). This
 * is the one deliberate, narrow exception to the app's default "nothing survives closing the app"
 * posture -- everything else the pipeline touches (raw audio, VAD state, per-session embeddings
 * for slots nobody chose to remember) still never reaches disk, exactly as
 * [PrivacyStorageAuditTest] verifies. A profile only exists here because a person using the app
 * explicitly tapped "remember this speaker" and confirmed the consent dialog -- this class has no
 * code path that writes a profile any other way.
 *
 * Two things make this materially harder to casually extract than an ordinary app file, matching
 * the owner's explicit "hard to pull with standard tools, no root" requirement:
 * - Stored in [Context.getNoBackupFilesDir], which Android itself excludes from `adb backup`,
 *   Auto Backup, and any OS-level backup/transfer flow -- not just a policy promise, a platform
 *   guarantee for that directory.
 * - Encrypted at rest with AES-256-GCM under a key that lives in the Android Keystore and never
 *   leaves it (hardware-backed on the 2023+ mid-range tier of §9 decision 2): the app only ever
 *   holds a handle, so copying the ciphertext off the device (a `run-as` pull of a debuggable
 *   build, a rooted phone) yields nothing without the device's secure hardware. Since §50 this is
 *   the platform's `KeyStore` and `Cipher` directly -- Jetpack Security, which used to wrap them,
 *   is deprecated with no successor, and the wrapping was about sixty lines' worth. The file is
 *   one format byte, the 12-byte IV the Keystore drew, and the ciphertext with its 128-bit tag,
 *   the file name bound in as associated data; written whole to a temp file and renamed into
 *   place, so a crash mid-write leaves the previous store, not half a file.
 *
 * Retention is enforced two ways, both from the owner's explicit design: a hard cap of
 * [MAX_PROFILES] (the free-tier ceiling -- "enough to accommodate a friends group," a larger cap
 * deliberately left for a not-yet-built commercial tier), and a rolling 5-day-since-last-seen
 * expiry swept once per app launch ([sweepExpired]) so an unused profile doesn't linger
 * indefinitely, while a speaker who keeps showing up (a classroom, a family dinner table) stays
 * recognized across consecutive days without the retention clock interrupting that.
 */
class SpeakerProfileStore(context: Context) : ProfileStore {

    private val appContext = context.applicationContext
    private val file = File(appContext.noBackupFilesDir, FILE_NAME)

    override val count: Int get() = loadAll().size
    override val isFull: Boolean get() = count >= MAX_PROFILES

    /** Never throws -- a corrupt or undecryptable file (a tampered byte, a Keystore key lost
     * across a factory reset) fails safe to "nothing remembered" rather than crashing the app. */
    override fun loadAll(): List<SpeakerProfile> {
        if (!file.exists()) return emptyList()
        return try {
            val json = JSONArray(String(decrypt(file.readBytes()), Charsets.UTF_8))
            (0 until json.length()).map { i -> profileFromJson(json.getJSONObject(i)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Returns the new profile's id, or null without writing anything if [MAX_PROFILES] is
     * already reached. */
    override fun save(
        name: String,
        embedding: FloatArray,
        now: Long,
        preferredColor: Int?,
        // Only ever passed explicitly by tests covering the migration: real callers are saving a
        // vector this build's model just produced. (Defaults live on ProfileStore.)
        embeddingModelId: String,
    ): String? {
        val profiles = loadAll()
        if (profiles.size >= MAX_PROFILES) return null
        val profile = SpeakerProfile(
            id = UUID.randomUUID().toString(),
            name = name,
            embedding = embedding,
            createdAtMs = now,
            lastSeenAtMs = now,
            preferredColor = preferredColor,
            embeddingModelId = embeddingModelId,
        )
        writeAll(profiles + profile)
        return profile.id
    }

    override fun delete(id: String) {
        writeAll(loadAll().filterNot { it.id == id })
    }

    /** The "attach my favourite color to this speaker forever" action -- a no-op if [id] isn't a
     * currently-stored profile (e.g. it expired or was deleted between load and this call). */
    override fun updateColor(id: String, color: Int) {
        writeAll(loadAll().map { if (it.id == id) it.copy(preferredColor = color) else it })
    }

    /** The Settings "wipe remembered speakers" control -- immediate, unconditional. */
    override fun wipeAll() {
        file.delete()
        tempFile().delete()
    }

    /** Called when a saved profile's voice was matched during a session, so it doesn't expire. */
    override fun markSeen(ids: Collection<String>, now: Long) {
        if (ids.isEmpty()) return
        val profiles = loadAll()
        writeAll(profiles.map { if (it.id in ids) it.copy(lastSeenAtMs = now) else it })
    }

    /**
     * Deletes every profile whose embedding came from a different model than this build uses, and
     * returns how many were removed (DEVELOPMENT_PLAN.md §30.9).
     *
     * This is the migration that makes an embedding-model change safe. The alternative -- keeping
     * the old vectors and comparing them against new ones -- does not fail loudly: cosine
     * similarity between embeddings from two unrelated models is just noise, so a remembered
     * "Anna" would sometimes match a stranger and be shown under her name. Dropping the profiles
     * costs the person one re-remember each and cannot mislabel anybody.
     *
     * Meant to run once per app launch, next to [sweepExpired]. The count is surfaced to the person
     * (MainViewModel), because a consent-gated store silently losing its contents would be a worse
     * surprise than being told why.
     */
    override fun purgeForeignModel(currentModelId: String): Int {
        val profiles = loadAll()
        val kept = profiles.filter { it.embeddingModelId == currentModelId }
        if (kept.size != profiles.size) writeAll(kept)
        return profiles.size - kept.size
    }

    /** Deletes any profile not seen within [retentionMs] of [now]. Returns how many were removed.
     * Meant to run once per app launch, per the design's "auto-deleted if this speaker wasn't
     * detected in the last 5 days" retention policy. */
    override fun sweepExpired(now: Long, retentionMs: Long): Int {
        val profiles = loadAll()
        val kept = profiles.filter { now - it.lastSeenAtMs <= retentionMs }
        if (kept.size != profiles.size) writeAll(kept)
        return profiles.size - kept.size
    }

    /**
     * The one-off clean-up for the move off Jetpack Security (DEVELOPMENT_PLAN.md §50): the old
     * store file, encrypted under a Tink keyset this build can no longer read, the preferences
     * file that keyset lived in, and the library's master key in the Keystore. Returns whether an
     * old store existed -- the person is then told their remembered voices are gone, since
     * nothing in this app may lose consented data silently (§30.9 set the precedent). Idempotent.
     */
    override fun purgeLegacyStorage(): Boolean {
        val legacy = File(appContext.noBackupFilesDir, LEGACY_FILE_NAME)
        val existed = legacy.exists()
        legacy.delete()
        // Best effort, both: a legacy leftover that cannot be removed must not stop the purge.
        try {
            appContext.deleteSharedPreferences(LEGACY_KEYSET_PREFS)
        } catch (_: Exception) {
        }
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(LEGACY_MASTER_KEY_ALIAS)) keyStore.deleteEntry(LEGACY_MASTER_KEY_ALIAS)
        } catch (_: Exception) {
        }
        return existed
    }

    private fun writeAll(profiles: List<SpeakerProfile>) {
        // The whole store is small (<= 8 profiles), so it is rewritten wholesale on every change:
        // a fresh IV each time, no in-place format to get wrong, and the rename is the commit.
        if (profiles.isEmpty()) {
            wipeAll()
            return
        }
        val json = JSONArray()
        profiles.forEach { json.put(it.toJson()) }
        val temp = tempFile()
        temp.writeBytes(encrypt(json.toString().toByteArray(Charsets.UTF_8)))
        if (!temp.renameTo(file)) {
            // A rename across the same directory failing is not a thing on Android's file systems;
            // if it ever does, fall back to the plain write rather than lose the save.
            file.writeBytes(temp.readBytes())
            temp.delete()
        }
    }

    private fun tempFile(): File = File(appContext.noBackupFilesDir, "$FILE_NAME.tmp")

    // ----- The crypto: AES-256-GCM under a Keystore key --------------------------------------------

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                // The Keystore draws the IV (randomised encryption), so no nonce is ever reused
                // by this code -- the one mistake GCM does not forgive.
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(FILE_NAME.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "unexpected GCM IV length ${iv.size}" }
        return byteArrayOf(FORMAT_VERSION) + iv + cipher.doFinal(plain)
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > 1 + IV_BYTES && blob[0] == FORMAT_VERSION) { "not a v$FORMAT_VERSION profile store" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, blob, 1, IV_BYTES))
        cipher.updateAAD(FILE_NAME.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(blob, 1 + IV_BYTES, blob.size - 1 - IV_BYTES)
    }

    private fun SpeakerProfile.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("embedding", JSONArray(embedding.map { it.toDouble() }))
        put("embeddingModelId", embeddingModelId)
        put("createdAtMs", createdAtMs)
        put("lastSeenAtMs", lastSeenAtMs)
        // JSONObject.put silently omits a null value entirely (rather than storing JSON null),
        // so a profile with no chosen color round-trips back to preferredColor = null via
        // optInt's own default below, not a stored sentinel.
        preferredColor?.let { put("preferredColor", it) }
    }

    private fun profileFromJson(obj: JSONObject): SpeakerProfile {
        val embeddingJson = obj.getJSONArray("embedding")
        return SpeakerProfile(
            id = obj.getString("id"),
            name = obj.getString("name"),
            embedding = FloatArray(embeddingJson.length()) { embeddingJson.getDouble(it).toFloat() },
            createdAtMs = obj.getLong("createdAtMs"),
            lastSeenAtMs = obj.getLong("lastSeenAtMs"),
            // Absent for any profile saved before this field existed, or one saved without a
            // color choice.
            preferredColor = if (obj.has("preferredColor")) obj.getInt("preferredColor") else null,
            // Absent only for profiles written before the stamp existed, which by definition came
            // from the TitaNet model this build no longer contains -- named explicitly rather than
            // defaulted to the current model, which would claim they are still usable.
            embeddingModelId = if (obj.has("embeddingModelId")) {
                obj.getString("embeddingModelId")
            } else {
                LEGACY_UNSTAMPED_MODEL_ID
            },
        )
    }

    companion object {
        /** The store since §50: AES-GCM under the app's own Keystore key. Public for the tests that
         * look at the bytes on disk; nothing else needs the name. */
        const val FILE_NAME = "speaker_profiles.gcm"
        private const val KEY_ALIAS = "de.konradvoelkel.laberampel.profiles"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val FORMAT_VERSION: Byte = 2

        /** Jetpack Security's traces, cleared by [purgeLegacyStorage] (§50). */
        const val LEGACY_FILE_NAME = "speaker_profiles.enc"
        const val LEGACY_KEYSET_PREFS = "__androidx_security_crypto_encrypted_file_pref__"
        const val LEGACY_MASTER_KEY_ALIAS = "_androidx_security_master_key_"

        /** Stand-in id for profiles stored before [SpeakerProfile.embeddingModelId] existed: every
         * one of those was written by TitaNet-small, the only model this app ever shipped before
         * 2026-09-09. */
        const val LEGACY_UNSTAMPED_MODEL_ID = "titanet-small-unstamped"

        // Free-tier cap, per the owner's explicit direction: "enough to accommodate a friends
        // group" -- a larger cap is deliberately left for a not-yet-built commercial tier, not
        // implemented here (no tiering/paywall infrastructure exists or is being added now).
        const val MAX_PROFILES = 8

        // Single source of truth for the retention window: the consent-dialog copy formats this
        // value in rather than hardcoding "5 days" as separate prose, so the two can't drift.
        const val RETENTION_DAYS = 5
        val RETENTION_MS: Long = TimeUnit.DAYS.toMillis(RETENTION_DAYS.toLong())
    }
}
