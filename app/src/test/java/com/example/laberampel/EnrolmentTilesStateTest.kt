package com.example.laberampel

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The tiles' state across a configuration change (DEVELOPMENT_PLAN.md §41.1, §46).
 *
 * Before §41.1 every tile's name field carried the same view id, so a rotation handed one tile's
 * text to every tile. Since §46 there is no view state to restore at all: [EnrolmentTilesState]
 * is a mirror of [EnrolmentSession], which is RAM and process-scoped and so survives a rotation
 * on its own, and a fresh holder -- what a recreated screen builds -- reads each tile's name back
 * by tile index. These cases pin that; the real recreation is covered on-device by
 * [MainActivityUiTest]. Plain JVM: no layoutlib, no Android.
 */
class EnrolmentTilesStateTest {

    @Before
    @After
    fun clearEnrolmentSession() {
        EnrolmentSession.clearAll()
    }

    private fun namesOnScreen(state: EnrolmentTilesState, tiles: Int): List<String> =
        (0 until tiles).map { state.names[it].orEmpty() }

    @Test
    fun eachNameStaysOnItsOwnTileAcrossAConfigChange() {
        val typed = listOf("Anna", "Bert", "Cleo")

        val before = EnrolmentTilesState()
        typed.forEachIndexed { tile, name -> before.setName(tile, name) }
        assertEquals(typed, namesOnScreen(before, 3))
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())

        // What a rotation does: the screen is recreated and builds a fresh holder from the
        // session, which the config change did not touch.
        val after = EnrolmentTilesState()

        assertEquals(typed, namesOnScreen(after, 3))
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())
    }

    /** The tile a name was typed into is the tile whose voice and colour it belongs to (§34.4), so
     * a gap in the middle has to survive as a gap, not slide up onto another speaker. */
    @Test
    fun aNamedTileBetweenTwoEmptyOnesKeepsItsPlace() {
        val before = EnrolmentTilesState()
        before.setName(1, "Bert")

        val after = EnrolmentTilesState()

        assertEquals(listOf("", "Bert", ""), namesOnScreen(after, 3))
        assertEquals(mapOf(1 to "Bert"), EnrolmentSession.names.toMap())
    }

    @Test
    fun namesAreTrimmedIntoTheSessionAndBlankOnesRemoved() {
        val state = EnrolmentTilesState()
        state.setName(0, "  Anna ")
        assertEquals("Anna", EnrolmentSession.names[0])
        assertEquals("Anna", state.names[0])

        state.setName(0, "   ")
        assertFalse(EnrolmentSession.names.containsKey(0))
        assertFalse(state.names.containsKey(0))
    }

    /** §41.1's second half: the caret comes back to the tile it was in, and only after a real
     * recreation -- a freeze the app's backgrounding caused, with no recreation after it, arms
     * nothing. */
    @Test
    fun theFocusedTileIsHandedOverAcrossARecreationOnly() {
        val state = EnrolmentTilesState()
        state.focusedTile = 2

        state.freezeFocusForRestore() // onSaveInstanceState
        state.focusedTile = NO_TILE // the teardown's own focus loss
        state.armFocusRestore() // the recreated Activity's onCreate, savedInstanceState != null
        assertEquals(2, state.takeFocusRestore())
        assertEquals(NO_TILE, state.takeFocusRestore())

        state.focusedTile = 1
        state.freezeFocusForRestore() // backgrounded, no recreation follows
        assertEquals(NO_TILE, state.takeFocusRestore())
    }

    @Test
    fun theFieldKeepsWhatWasTypedWhileTheSessionKeepsTheTrimmedName() {
        val state = EnrolmentTilesState()
        state.onFieldChange(0, androidx.compose.ui.text.input.TextFieldValue("Anna "))
        assertEquals("Anna ", state.fieldValue(0).text)
        assertEquals("Anna", EnrolmentSession.names[0])

        state.clearTile(0)
        assertEquals("", state.fieldValue(0).text)
    }

    @Test
    fun clearingATileDropsItsSeedAndItsName() {
        EnrolmentSession.seeds[1] = FloatArray(4) { 0.25f }
        val state = EnrolmentTilesState()
        state.setName(1, "Bert")
        assertTrue(1 in state.enrolledTiles)

        state.clearTile(1)

        assertFalse(1 in state.enrolledTiles)
        assertFalse(EnrolmentSession.seeds.containsKey(1))
        assertFalse(EnrolmentSession.names.containsKey(1))
        assertFalse(state.names.containsKey(1))
    }
}
