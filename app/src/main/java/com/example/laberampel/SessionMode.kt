package com.example.laberampel

/**
 * The three ways a session can run (DEVELOPMENT_PLAN.md §34.2). Exactly one per session, chosen
 * on the setup screen and stored in [AppSettings.sessionMode]; the service reads it once at start.
 *
 * Nothing about the mode changes what is persisted: none of them writes audio or embeddings.
 */
enum class SessionMode {
    /** VAD → segments → embedding → clustering → per-voice time, turns, loudness. The default. */
    VOICES,

    /** VAD → segments → embedding → adult/child classifier (§34.6). No clustering, no identity:
     * two bars, adults and children. Needs the classifier asset; unavailable without it. */
    ADULTS_VS_CHILDREN,

    /** VAD + frame RMS only; the embedder is never loaded. A level meter with a "too loud" line
     * (§34.5). The one mode allowed to use the classic traffic-light colours (§34.1 decision 16),
     * because there is no person behind the colour. */
    LEVEL_ONLY,
    ;

    /** Whether the per-speaker loudness marker is on unless the person has said otherwise
     * (§34.5): off for a family table, on for the school modes. */
    val showsLoudnessByDefault: Boolean get() = this != VOICES

    /** Whether the pipeline produces speaker embeddings at all. */
    val usesEmbedder: Boolean get() = this != LEVEL_ONLY
}

/**
 * Group presets (DEVELOPMENT_PLAN.md §34.3): one tap instead of knowing which way to turn the
 * knob. The three named presets map to the similarity threshold §30.10 measured for each kind of
 * room; [CUSTOM] means the knob was moved by hand and its value stands.
 */
enum class GroupPreset(val threshold: Float?) {
    ADULTS(0.40f),
    MIXED(0.50f),
    CHILDREN(0.55f),
    CUSTOM(null),
    ;

    /** The threshold a session should run with under this preset, given the knob's own value. */
    fun thresholdFor(knobValue: Float): Float = threshold ?: knobValue.coerceIn(0f, 1f)

    companion object {
        /** The named preset whose threshold equals [threshold] (to float tolerance), else [CUSTOM].
         * Used to keep the chips honest when the knob happens to land exactly on a preset. */
        fun matching(threshold: Float): GroupPreset =
            entries.firstOrNull { it.threshold != null && kotlin.math.abs(it.threshold - threshold) < 1e-4f } ?: CUSTOM
    }
}
