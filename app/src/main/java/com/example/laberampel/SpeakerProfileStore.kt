package com.example.laberampel

import android.content.Context
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One remembered speaker (DEVELOPMENT_PLAN.md §11.2): a name plus a voice-embedding centroid.
 * [preferredColor] (ARGB, added 2026-09-05) is the "attach my favourite color to this speaker
 * forever" feature -- null for profiles saved before that existed, or for a speaker who was
 * remembered without ever picking a color, in which case display falls back to the ordinary
 * per-slot palette cycle (MainActivity.SPEAKER_COLORS) same as any non-remembered speaker. */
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
 * explicitly tapped "remember this speaker" and confirmed the consent dialog
 * (`MainActivity.showRememberSpeakerConsentDialog`) -- this class has no code path that writes a
 * profile any other way.
 *
 * Two things make this materially harder to casually extract than an ordinary app file, matching
 * the owner's explicit "hard to pull with standard tools, no root" requirement:
 * - Stored in [Context.getNoBackupFilesDir], which Android itself excludes from `adb backup`,
 *   Auto Backup, and any OS-level backup/transfer flow -- not just a policy promise, a platform
 *   guarantee for that directory.
 * - Encrypted at rest with [EncryptedFile] (AES256-GCM) under a [MasterKey] that lives in the
 *   platform Keystore, hardware-backed on the 2023+ mid-range device tier this app targets (§9
 *   decision 2) -- the key material itself never touches app-readable storage, so copying the raw
 *   ciphertext file (e.g. off a rooted device, or a debuggable-app `run-as` pull) doesn't yield
 *   the plaintext without also compromising the device's secure hardware.
 *
 * Retention is enforced two ways, both from the owner's explicit design (not a default the
 * library gives you): a hard cap of [MAX_PROFILES] (the free-tier ceiling -- "enough to accommodate
 * a friends group," a larger cap deliberately left for a not-yet-built commercial tier), and a
 * rolling 5-day-since-last-seen expiry swept once per app launch ([sweepExpired]) so an unused
 * profile doesn't linger indefinitely, while a speaker who keeps showing up (a classroom, a family
 * dinner table) stays recognized across consecutive days without the retention clock interrupting
 * that.
 */
class SpeakerProfileStore(context: Context) {

    private val appContext = context.applicationContext
    private val file = File(appContext.noBackupFilesDir, FILE_NAME)

    // androidx.security:security-crypto 1.1.0 marks MasterKey/EncryptedFile @Deprecated (Google
    // stopped actively maintaining this convenience wrapper) without removing them or shipping a
    // like-for-like replacement artifact. Still cryptographically sound AES256-GCM over a
    // hardware Keystore key, so kept deliberately rather than hand-rolling raw KeyStore + Cipher
    // now -- worth revisiting if this artifact is ever pulled from Maven, not before.
    private val masterKey by lazy {
        MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    val count: Int get() = loadAll().size
    val isFull: Boolean get() = count >= MAX_PROFILES

    /** Never throws -- a corrupt or undecryptable file (e.g. Keystore key lost across a factory
     * reset) fails safe to "nothing remembered" rather than crashing the app. */
    fun loadAll(): List<SpeakerProfile> {
        if (!file.exists()) return emptyList()
        return try {
            val bytes = encryptedFile().openFileInput().use { it.readBytes() }
            val json = JSONArray(String(bytes, Charsets.UTF_8))
            (0 until json.length()).map { i -> profileFromJson(json.getJSONObject(i)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Returns the new profile's id, or null without writing anything if [MAX_PROFILES] is
     * already reached. */
    fun save(
        name: String,
        embedding: FloatArray,
        now: Long = System.currentTimeMillis(),
        preferredColor: Int? = null,
        // Only ever passed explicitly by tests covering the migration: real callers are saving a
        // vector this build's model just produced.
        embeddingModelId: String = SpeakerEmbedder.MODEL_ID,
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

    fun delete(id: String) {
        writeAll(loadAll().filterNot { it.id == id })
    }

    /** The "attach my favourite color to this speaker forever" action -- a no-op if [id] isn't a
     * currently-stored profile (e.g. it expired or was deleted between load and this call). */
    fun updateColor(id: String, color: Int) {
        writeAll(loadAll().map { if (it.id == id) it.copy(preferredColor = color) else it })
    }

    /** The Settings "wipe remembered speakers" control -- immediate, unconditional. */
    fun wipeAll() {
        file.delete()
    }

    /** Called when a saved profile's voice was matched during a session, so it doesn't expire. */
    fun markSeen(ids: Collection<String>, now: Long = System.currentTimeMillis()) {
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
     * (MainActivity), because a consent-gated store silently losing its contents would be a worse
     * surprise than being told why.
     */
    fun purgeForeignModel(currentModelId: String = SpeakerEmbedder.MODEL_ID): Int {
        val profiles = loadAll()
        val kept = profiles.filter { it.embeddingModelId == currentModelId }
        if (kept.size != profiles.size) writeAll(kept)
        return profiles.size - kept.size
    }

    /** Deletes any profile not seen within [retentionMs] of [now]. Returns how many were removed.
     * Meant to run once per app launch (`MainActivity.onCreate`), per the design's "auto-deleted
     * if this speaker wasn't detected in the last 5 days" retention policy. */
    fun sweepExpired(now: Long = System.currentTimeMillis(), retentionMs: Long = RETENTION_MS): Int {
        val profiles = loadAll()
        val kept = profiles.filter { now - it.lastSeenAtMs <= retentionMs }
        if (kept.size != profiles.size) writeAll(kept)
        return profiles.size - kept.size
    }

    private fun writeAll(profiles: List<SpeakerProfile>) {
        // EncryptedFile refuses to write over a file that already exists (avoids nonce reuse) --
        // the whole store is small (<=8 profiles), so rewriting it wholesale on every change is
        // simpler and safer than an in-place update format.
        if (file.exists()) file.delete()
        if (profiles.isEmpty()) return
        val json = JSONArray()
        profiles.forEach { json.put(it.toJson()) }
        encryptedFile().openFileOutput().use { it.write(json.toString().toByteArray(Charsets.UTF_8)) }
    }

    private fun encryptedFile(): EncryptedFile = EncryptedFile.Builder(
        appContext,
        file,
        masterKey,
        EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
    ).build()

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
        private const val FILE_NAME = "speaker_profiles.enc"

        /** Stand-in id for profiles stored before [SpeakerProfile.embeddingModelId] existed: every
         * one of those was written by TitaNet-small, the only model this app ever shipped before
         * 2026-09-09. */
        const val LEGACY_UNSTAMPED_MODEL_ID = "titanet-small-unstamped"

        // Free-tier cap, per the owner's explicit direction: "enough to accommodate a friends
        // group" -- a larger cap is deliberately left for a not-yet-built commercial tier, not
        // implemented here (no tiering/paywall infrastructure exists or is being added now).
        const val MAX_PROFILES = 8

        // Single source of truth for the retention window: MainActivity's consent-dialog copy
        // formats this value in rather than hardcoding "5 days" as separate prose, so the two
        // can't drift apart the way a duplicated literal could.
        const val RETENTION_DAYS = 5
        val RETENTION_MS: Long = TimeUnit.DAYS.toMillis(RETENTION_DAYS.toLong())
    }
}
