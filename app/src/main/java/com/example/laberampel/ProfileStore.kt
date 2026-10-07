package com.example.laberampel

/**
 * The remembered-speaker store as the ViewModel uses it (DEVELOPMENT_PLAN.md §11.2, §49).
 * [SpeakerProfileStore] is the one real implementation -- Keystore-encrypted, no-backup directory,
 * cap 8, 5-day expiry, model-stamped; the test fake is a list in memory. The signatures mirror
 * the store's, defaults included, so the store's own tests keep calling it as before.
 */
interface ProfileStore {
    val count: Int
    val isFull: Boolean
    fun loadAll(): List<SpeakerProfile>

    /** Returns the new profile's id, or null without writing anything if the cap is reached. */
    fun save(
        name: String,
        embedding: FloatArray,
        now: Long = System.currentTimeMillis(),
        preferredColor: Int? = null,
        embeddingModelId: String = SpeakerEmbedder.MODEL_ID,
    ): String?

    fun delete(id: String)
    fun updateColor(id: String, color: Int)
    fun wipeAll()
    fun markSeen(ids: Collection<String>, now: Long = System.currentTimeMillis())

    /** Deletes profiles written by another embedding model; returns how many went (§30.9). */
    fun purgeForeignModel(currentModelId: String = SpeakerEmbedder.MODEL_ID): Int

    /** Clears what the pre-§50 store left behind; true if an old store existed (the person is told). */
    fun purgeLegacyStorage(): Boolean

    /** Deletes any profile not seen within [retentionMs] of [now]; returns how many went. */
    fun sweepExpired(now: Long = System.currentTimeMillis(), retentionMs: Long = SpeakerProfileStore.RETENTION_MS): Int
}
