package com.example.laberampel

import android.os.Parcelable
import android.util.SparseArray
import androidx.appcompat.widget.AppCompatEditText
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The tiles' state across a configuration change (DEVELOPMENT_PLAN.md §41.1).
 *
 * Every tile's name field is built by the same code and so carries the same
 * `R.id.enrolmentTileName`. The platform's view-state map is keyed by view id, so before §41.1 a
 * rotation saved one tile's text and handed that single copy to every tile on the way back -- and
 * each restore fired the field's watcher, which wrote the copy into [EnrolmentSession], so the
 * wrong names then rode into the session itself.
 *
 * Exercises the save/restore *mechanism* directly, which is what a rotation runs: a real
 * [android.app.Activity] recreation is covered on-device by [MainActivityUiTest]. Needs a real
 * Android `Context`/theme to build the tiles at all, which [Paparazzi]'s layoutlib-backed context
 * provides without a device, the same way [RotaryKnobViewTest] does -- state assertions, no pixels.
 */
class EnrolmentTilesStateTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "Theme.Laberampel")

    @Before
    @After
    fun clearEnrolmentSession() {
        EnrolmentSession.clearAll()
    }

    /** A fresh view built the way [MainActivity.onCreate] builds it: from the XML id, then a count. */
    private fun tiles(count: Int) = EnrolmentTilesView(paparazzi.context).apply {
        id = R.id.enrolmentTiles
        setTileCount(count)
    }

    private fun nameField(tiles: EnrolmentTilesView, tile: Int): AppCompatEditText =
        tiles.getChildAt(tile).findViewById(R.id.enrolmentTileName)

    private fun namesOnScreen(tiles: EnrolmentTilesView): List<String> =
        (0 until tiles.childCount).map { nameField(tiles, it).text.toString() }

    @Test
    fun eachNameStaysOnItsOwnTileAcrossAConfigChange() {
        val typed = listOf("Anna", "Bert", "Cleo")

        val before = tiles(3)
        typed.forEachIndexed { tile, name -> nameField(before, tile).setText(name) }
        assertEquals(typed, namesOnScreen(before))
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())

        val container = SparseArray<Parcelable>()
        before.saveHierarchyState(container)

        // What a rotation does: the Activity is recreated, so the tiles are built again from
        // EnrolmentSession (RAM, and so untouched by the config change), then the platform pushes
        // the saved view state back in.
        val after = tiles(3)
        after.restoreHierarchyState(container)

        assertEquals(typed, namesOnScreen(after))
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())
    }

    /** The tile a name was typed into is the tile whose voice and colour it belongs to (§34.4), so
     * a gap in the middle has to survive as a gap, not slide up onto another speaker. */
    @Test
    fun aNamedTileBetweenTwoEmptyOnesKeepsItsPlace() {
        val before = tiles(3)
        nameField(before, 1).setText("Bert")

        val container = SparseArray<Parcelable>()
        before.saveHierarchyState(container)

        val after = tiles(3)
        after.restoreHierarchyState(container)

        assertEquals(listOf("", "Bert", ""), namesOnScreen(after))
        assertEquals(mapOf(1 to "Bert"), EnrolmentSession.names.toMap())
    }
}
