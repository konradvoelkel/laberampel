package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who the slots are (DEVELOPMENT_PLAN.md §11.1, §11.2, §34.4, §49), on the JVM with a fake store. */
class SpeakerIdentitiesTest {

    private val strings = FakeStrings()

    private fun identities(store: FakeProfileStore = FakeProfileStore(), saved: SavedValues = MapSavedValues()) =
        SpeakerIdentities(saved, store, strings)

    @Test
    fun enrolledTilesTakeTheFirstSlotsThenRememberedThenNamedButUnrecordedTiles() {
        val ids = identities()

        // Tiles 0 and 2 named, only tile 0 recorded; one remembered profile was seeded by the service.
        ids.applyEnrolmentNames(
            tileNames = mapOf(0 to "Anna", 2 to "Cleo"),
            enrolledTiles = listOf(0),
            enrolledCount = 1,
            rememberedCount = 1,
            speakerCount = 3,
        )

        // Slot 0 is the enrolled tile 0, slot 1 belongs to the remembered profile (named by
        // seedFromService, not here), slot 2 is the next free slot and gets tile 2's name.
        assertEquals(mapOf(0 to "Anna", 2 to "Cleo"), ids.names.toMap())
        assertEquals(strings.color(SpeakerColorPicker.PALETTE[0]), ids.colors.getValue(0))
        assertEquals(strings.color(SpeakerColorPicker.PALETTE[2]), ids.colors.getValue(2))
        assertFalse(ids.colors.containsKey(1))
    }

    @Test
    fun anEnrolledTileWithoutANameClearsAStaleNameOnItsSlot() {
        val ids = identities().apply { rename(0, "Old") }
        ids.applyEnrolmentNames(tileNames = emptyMap(), enrolledTiles = listOf(1), enrolledCount = 1, rememberedCount = 0, speakerCount = 3)
        assertNull(ids.names[0])
    }

    /** §52.4, the finding from the owner's session: one "Konrad" and two "Ravi"s in the ring. */
    @Test
    fun aNameATileAssignsIsDroppedFromTheSlotAnEarlierSessionLeftItOn() {
        val ids = identities().apply {
            rename(2, "Ravi") // typed in an earlier session, where slot 2 was the next free one
            pickColor(2, 0xFF112233.toInt())
            rename(3, "Bert") // a name no tile claims today
        }

        // Today: tile 0 enrolled as "Konrad", tile 1 typed "Ravi" -- which lands on slot 1.
        ids.applyEnrolmentNames(
            tileNames = mapOf(0 to "Konrad", 1 to "Ravi"),
            enrolledTiles = listOf(0),
            enrolledCount = 1,
            rememberedCount = 0,
            speakerCount = 3,
        )

        assertEquals(mapOf(0 to "Konrad", 1 to "Ravi", 3 to "Bert"), ids.names.toMap())
        // The stale row's colour goes with its name, or it keeps a shade that is now someone else's.
        assertNull(ids.colors[2])
    }

    /** Both sides arrive trimmed -- tiles through `EnrolmentTiles.setName`, slots through
     * [SpeakerIdentities.rename] -- so case is the difference a person actually produces. */
    @Test
    fun theDuplicateItDropsIsTheSameNameInAnotherCase() {
        val ids = identities().apply { rename(2, "ravi") }
        ids.applyEnrolmentNames(
            tileNames = mapOf(0 to "Ravi"),
            enrolledTiles = listOf(0),
            enrolledCount = 1,
            rememberedCount = 0,
            speakerCount = 3,
        )
        assertEquals(mapOf(0 to "Ravi"), ids.names.toMap())
    }

    @Test
    fun aRememberedSlotKeepsItsNameWhenATileAssignsTheSameOne() {
        val ids = identities()
        ids.seedFromService(
            profileIds = mapOf(1 to "p1"),
            profiles = mapOf(1 to SpeakerProfile("p1", "Ravi", floatArrayOf(1f), 0L, 0L)),
        )

        ids.applyEnrolmentNames(
            tileNames = mapOf(0 to "Konrad", 1 to "Ravi"),
            enrolledTiles = listOf(0),
            enrolledCount = 1,
            rememberedCount = 1,
            speakerCount = 3,
        )

        // Slot 1 is the recognised voice from the consented store, slot 2 the tile that typed the
        // same name: a real double, visible and renameable, not a leftover to delete silently.
        assertEquals(mapOf(0 to "Konrad", 1 to "Ravi", 2 to "Ravi"), ids.names.toMap())
    }

    @Test
    fun namesAndColoursSurviveIntoAFreshHolder() {
        val saved = MapSavedValues()
        val ids = identities(saved = saved)
        ids.rename(1, "  Bert ")
        ids.pickColor(1, 0xFF112233.toInt())
        ids.rename(0, "   ")

        val restored = identities(saved = saved)
        assertEquals(mapOf(1 to "Bert"), restored.names.toMap())
        assertEquals(mapOf(1 to 0xFF112233.toInt()), restored.colors.toMap())
    }

    @Test
    fun rememberSavesWithTheSessionColourAndForgetRevertsEverything() {
        val store = FakeProfileStore()
        val ids = identities(store)
        ids.rename(0, "Anna")
        ids.pickColor(0, 0xFF445566.toInt())

        assertTrue(ids.remember(0, "Anna", floatArrayOf(0.5f, 0.5f)))

        assertEquals(1, store.count)
        assertEquals("Anna", store.profiles.single().name)
        assertEquals(0xFF445566.toInt(), store.profiles.single().preferredColor)
        assertEquals(store.profiles.single().id, ids.profileIdsBySlot[0])
        assertEquals(1, ids.rememberedCount)

        // A colour picked afterwards becomes the profile's "forever" colour at once.
        ids.pickColor(0, 0xFF778899.toInt())
        assertEquals(0xFF778899.toInt(), store.profiles.single().preferredColor)

        ids.forget(0)
        assertEquals(0, store.count)
        assertNull(ids.names[0])
        assertNull(ids.colors[0])
        assertFalse(ids.profileIdsBySlot.containsKey(0))
        assertEquals(0, ids.rememberedCount)
    }

    @Test
    fun aFullStoreRefusesWithoutChangingTheSlot() {
        val store = FakeProfileStore(List(SpeakerProfileStore.MAX_PROFILES) { i -> SpeakerProfile("id$i", "P$i", floatArrayOf(1f), 0L, 0L) })
        val ids = identities(store)
        assertFalse(ids.remember(0, "Anna", floatArrayOf(0.5f)))
        assertFalse(ids.profileIdsBySlot.containsKey(0))
        assertEquals(SpeakerProfileStore.MAX_PROFILES, ids.rememberedCount)
    }

    @Test
    fun wipeRevertsOnlyTheSlotsThatCameFromTheStore() {
        val store = FakeProfileStore()
        val ids = identities(store)
        ids.rename(0, "Anna")
        ids.remember(0, "Anna", floatArrayOf(1f))
        ids.rename(1, "Bert") // never remembered

        ids.wipeAll()

        assertEquals(1, store.wipes)
        assertEquals(mapOf(1 to "Bert"), ids.names.toMap())
        assertTrue(ids.profileIdsBySlot.isEmpty())
    }

    @Test
    fun seedingFromTheServiceNamesAndColoursTheRememberedSlots() {
        val ids = identities()
        ids.seedFromService(
            profileIds = mapOf(2 to "p2"),
            profiles = mapOf(2 to SpeakerProfile("p2", "Cleo", floatArrayOf(1f), 0L, 0L, preferredColor = 7)),
        )
        assertEquals("Cleo", ids.names[2])
        assertEquals(7, ids.colors[2])
        assertEquals("p2", ids.profileIdsBySlot[2])
    }

    @Test
    fun displayNamesFallBackToTheSlotNumberAndToTheClassLabelsInTheAdultsMode() {
        val ids = identities().apply { rename(0, "Anna") }
        assertEquals("Anna", ids.displayNameFor(0, SessionMode.VOICES))
        assertEquals("#${R.string.speaker_row_format}(2)", ids.displayNameFor(1, SessionMode.VOICES))
        assertEquals("#${R.string.class_adults}", ids.displayNameFor(AdultChildClassifier.SLOT_ADULTS, SessionMode.ADULTS_VS_CHILDREN))
        assertEquals("#${R.string.class_children}", ids.displayNameFor(AdultChildClassifier.SLOT_CHILDREN, SessionMode.ADULTS_VS_CHILDREN))
    }
}
