package com.example.laberampel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap

/**
 * Who the slots are (DEVELOPMENT_PLAN.md §11.1, §11.2, §49; before, fields of the ViewModel):
 * the names people typed, the colours they picked, and which slots are remembered speakers.
 *
 * Names and colours are in memory, scoped to the app process, NOT to a single session: they
 * survive a Stop → Start cycle deliberately (owner feedback 2026-09-04), and ride in
 * [SavedValues] across process death. A heuristic, not a guaranteed identity match -- the
 * clusterer cold-starts its centroids every session, so "slot 0" is whoever speaks first --
 * unless the speaker was remembered (§11.2) or enrolled (§34.4), in which case the service seeds
 * their slot and [seedFromService] / [applyEnrolmentNames] put the name back on it.
 */
class SpeakerIdentities(
    private val saved: SavedValues,
    private val profileStore: ProfileStore,
    private val strings: Strings,
) {
    val names: SnapshotStateMap<Int, String> = mutableStateMapOf<Int, String>().also { it.putAll(restore(KEY_NAME_SLOTS, KEY_NAME_VALUES)) }
    val colors: SnapshotStateMap<Int, Int> = mutableStateMapOf<Int, Int>().also { it.putAll(restoreColors()) }

    /** Slot -> remembered profile id, for the session: seeded on connect, kept in sync as the
     * person remembers and forgets mid-session. */
    val profileIdsBySlot: SnapshotStateMap<Int, String> = mutableStateMapOf()

    var rememberedCount: Int by mutableIntStateOf(0)
        private set

    init {
        refreshRememberedCount()
    }

    fun displayNameFor(slot: Int, mode: SessionMode): String {
        if (mode == SessionMode.ADULTS_VS_CHILDREN) {
            return strings.get(if (slot == AdultChildClassifier.SLOT_CHILDREN) R.string.class_children else R.string.class_adults)
        }
        return names[slot] ?: strings.get(R.string.speaker_row_format, slot + 1)
    }

    /** The chosen colour, else the slot's place in the palette (§34.7). */
    fun color(slot: Int): Int = colors[slot] ?: strings.color(SpeakerColorPicker.PALETTE[slot % SpeakerColorPicker.PALETTE.size])

    /** On connect: each remembered speaker's name and colour from their seeded profile, so a
     * recognised voice looks like the same speaker again instead of "Speaker N". */
    fun seedFromService(profileIds: Map<Int, String>, profiles: Map<Int, SpeakerProfile>) {
        profileIdsBySlot.clear()
        profileIdsBySlot.putAll(profileIds)
        profiles.forEach { (slot, profile) ->
            names[slot] = profile.name
            profile.preferredColor?.let { colors[slot] = it }
        }
        persist()
    }

    /**
     * Names and colours from the setup tiles onto the slots the service gave them (§34.4): the
     * enrolled tiles are slots 0 until [enrolledCount] in tile order, remembered profiles follow,
     * and a tile with a name but no recording is assigned to the next slots in tile order -- the
     * same speaking-order heuristic ordinary names have always used, no better and no worse.
     */
    fun applyEnrolmentNames(
        tileNames: Map<Int, String>,
        enrolledTiles: List<Int>,
        enrolledCount: Int,
        rememberedCount: Int,
        speakerCount: Int,
    ) {
        val assigned = mutableSetOf<Int>()
        val enrolled = enrolledTiles.take(enrolledCount)
        enrolled.forEachIndexed { slot, tile ->
            tileNames[tile]?.let { names[slot] = it } ?: names.remove(slot)
            colors[slot] = strings.color(SpeakerColorPicker.PALETTE[tile % SpeakerColorPicker.PALETTE.size])
            assigned += slot
        }
        var nextSlot = enrolledCount + rememberedCount
        (0 until speakerCount).filter { it !in enrolled && !tileNames[it].isNullOrBlank() }.forEach { tile ->
            names[nextSlot] = tileNames.getValue(tile)
            colors[nextSlot] = strings.color(SpeakerColorPicker.PALETTE[tile % SpeakerColorPicker.PALETTE.size])
            assigned += nextSlot
            nextSlot++
        }
        dropNamesTheTilesJustClaimed(assigned)
        persist()
    }

    /**
     * §52.4, from the owner's own session on the Pixel: the ring showed "Konrad" and two rows both
     * named "Ravi" in the same blue. Names persist per slot across sessions (above), the clusterer
     * cold-starts, and [applyEnrolmentNames] writes only the slots it assigns -- so "Ravi" on slot
     * 2 from yesterday survives into a session that types "Ravi" into tile 1. The tiles are this
     * session's truth, so wherever one assigns a name, that name goes from every other slot. The
     * colour goes with it, or the stale row keeps a shade that now belongs to someone else.
     *
     * Remembered slots are exempt: their name came from the consented store via [seedFromService]
     * and is a real identity match, not a leftover. A duplicate there means the same person is
     * both enrolled and remembered, which the person can see and rename.
     */
    private fun dropNamesTheTilesJustClaimed(assigned: Set<Int>) {
        val claimed = assigned.mapNotNull { names[it]?.trim()?.takeIf(String::isNotEmpty) }
        if (claimed.isEmpty()) return
        names.keys.toList()
            .filter { it !in assigned && it !in profileIdsBySlot }
            .filter { slot -> claimed.any { it.equals(names.getValue(slot).trim(), ignoreCase = true) } }
            .forEach { slot ->
                names.remove(slot)
                colors.remove(slot)
            }
    }

    /** A blank name removes the custom one; the display falls back to "Speaker N". */
    fun rename(slot: Int, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) names.remove(slot) else names[slot] = trimmed
        persist()
    }

    /** Already remembered -- the new colour becomes the "forever" one right away. */
    fun pickColor(slot: Int, color: Int) {
        colors[slot] = color
        profileIdsBySlot[slot]?.let { profileStore.updateColor(it, color) }
        persist()
    }

    /** Only after the consent checkbox (§11.2). Carries an already-chosen session colour over so
     * it becomes the "forever" one from the moment of remembering. False when the store is full. */
    fun remember(slot: Int, name: String, embedding: FloatArray): Boolean {
        val id = profileStore.save(name, embedding, preferredColor = colors[slot]) ?: return false
        profileIdsBySlot[slot] = id
        refreshRememberedCount()
        return true
    }

    /** Reverts the display name and colour too, not just the bookkeeping -- otherwise the card
     * still shows the old name/colour with nothing that looks forgotten. */
    fun forget(slot: Int) {
        profileIdsBySlot.remove(slot)?.let { profileStore.delete(it) }
        names.remove(slot)
        colors.remove(slot)
        refreshRememberedCount()
        persist()
    }

    /** Wipes the store and reverts the slots that came from it; a name or colour set for a
     * speaker who was never remembered is untouched. */
    fun wipeAll() {
        profileStore.wipeAll()
        profileIdsBySlot.keys.toList().forEach { slot ->
            names.remove(slot)
            colors.remove(slot)
        }
        profileIdsBySlot.clear()
        refreshRememberedCount()
        persist()
    }

    /** A new session: the slots are new slots. */
    fun clearProfileIds() {
        profileIdsBySlot.clear()
    }

    fun refreshRememberedCount() {
        rememberedCount = profileStore.count
    }

    private fun persist() {
        saved[KEY_NAME_SLOTS] = names.keys.toIntArray()
        saved[KEY_NAME_VALUES] = names.keys.map { names.getValue(it) }.toTypedArray()
        saved[KEY_COLOR_SLOTS] = colors.keys.toIntArray()
        saved[KEY_COLOR_VALUES] = colors.keys.map { colors.getValue(it) }.toIntArray()
    }

    private fun restore(slotsKey: String, valuesKey: String): Map<Int, String> {
        val slots = saved.get<IntArray>(slotsKey) ?: return emptyMap()
        val values = saved.get<Array<String>>(valuesKey) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private fun restoreColors(): Map<Int, Int> {
        val slots = saved.get<IntArray>(KEY_COLOR_SLOTS) ?: return emptyMap()
        val values = saved.get<IntArray>(KEY_COLOR_VALUES) ?: return emptyMap()
        return slots.indices.associate { slots[it] to values[it] }
    }

    private companion object {
        const val KEY_NAME_SLOTS = "speakerNames.slots"
        const val KEY_NAME_VALUES = "speakerNames.values"
        const val KEY_COLOR_SLOTS = "speakerColors.slots"
        const val KEY_COLOR_VALUES = "speakerColors.values"
    }
}
