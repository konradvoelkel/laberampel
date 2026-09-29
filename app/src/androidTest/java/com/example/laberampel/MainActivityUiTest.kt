package com.example.laberampel

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import androidx.appcompat.widget.AppCompatEditText
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.accessibility.AccessibilityChecks
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.hamcrest.CoreMatchers.containsString
import org.hamcrest.CoreMatchers.not
import org.junit.After
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bare-minimum Espresso coverage for MainActivity's static UI (DEVELOPMENT_PLAN.md §10.1), plus
 * the setup screen's survival of a rotation (§41).
 * Deliberately does NOT start a capture session -- that pulls in the RECORD_AUDIO permission
 * flow, the foreground service, and full ONNX model loading, a heavier and more flake-prone test
 * left for later.
 *
 * [AccessibilityChecks.enable] runs Espresso's accessibility scanner against every view touched
 * by every test in this class, so a touch-target-too-small or missing-contentDescription
 * regression -- like the ones fixed by hand in Phase 5 -- fails the build automatically instead
 * of needing a manual TalkBack check.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityUiTest {

    @get:Rule
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun mainScreenShowsCoreControlsBeforeAnySessionStarts() {
        onView(withId(R.id.toolbar)).check(matches(isDisplayed()))
        onView(withId(R.id.tvSetupHeadline)).check(matches(withText(R.string.setup_headline)))
        onView(withId(R.id.speakerCountChips)).check(matches(isDisplayed()))
        onView(withId(R.id.tvStatus)).check(matches(withText(R.string.status_stopped)))
        onView(withId(R.id.btnRecord)).check(matches(isDisplayed()))
        onView(withId(R.id.tvPrivacyNote)).check(matches(withText(R.string.privacy_note)))
        // Nothing to dismiss before a session has run (DEVELOPMENT_PLAN.md §29.4 W3's "before").
        onView(withId(R.id.btnNewSession)).check(matches(not(isDisplayed())))
    }

    @Test
    fun speakerCountChipsCoverTheSupportedRangeAndDefaultToThree() {
        onView(withId(R.id.speakerCountChips)).check { view, _ ->
            val group = view as com.google.android.material.chip.ChipGroup
            val chips = (0 until group.childCount).map { group.getChildAt(it) as Chip }
            assertEquals(listOf("2", "3", "4", "5", "6", "7", "8"), chips.map { it.text.toString() })
            assertEquals("3", chips.single { it.isChecked }.text.toString())
        }
    }

    @Test
    fun tappingACountChipSelectsItAndDeselectsTheDefault() {
        onView(withText("5")).perform(click())

        onView(withId(R.id.speakerCountChips)).check { view, _ ->
            val group = view as com.google.android.material.chip.ChipGroup
            val checked = (0 until group.childCount)
                .map { group.getChildAt(it) as Chip }
                .single { it.isChecked }
            assertEquals("5", checked.text.toString())
        }
    }

    @Test
    fun settingsDialogOpensAndCancelDismissesIt() {
        onView(withId(R.id.action_settings)).perform(click())

        onView(withId(R.id.rgVadMode)).check(matches(isDisplayed()))
        onView(withId(R.id.knobThreshold)).check(matches(isDisplayed()))

        onView(withText(R.string.settings_cancel)).perform(click())
        onView(withText(R.string.settings_threshold_label)).check(doesNotExist())
    }

    /**
     * The one link out of the app (DEVELOPMENT_PLAN.md §43): the site, and the browser version
     * named next to it. Checks the control is reachable and labelled -- the button carries its own
     * content description because "Open laberampel.de" read aloud does not say that it leaves the
     * app -- and that the copy still names the address [SiteLinks.BROWSER_APP] points at.
     *
     * Does not assert that a browser exists: since Android 11 `resolveActivity` answers only for
     * packages the app can see, and this app declares no `<queries>`, so it cannot see browsers at
     * all -- deliberately, since enumerating them would tell it something about the device for no
     * benefit (§43). The app's own answer to that is a try/catch around `startActivity`, and the
     * tap itself is verified by hand on the emulator; clicking here would hand the screen to a
     * browser mid-suite.
     */
    @Test
    fun theSettingsDialogOffersTheWebsiteAndNamesTheBrowserVersion() {
        onView(withId(R.id.action_settings)).perform(click())

        onView(withId(R.id.btnWebsite)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(R.id.btnWebsite)).check(matches(withContentDescription(R.string.settings_open_website_description)))
        onView(withId(R.id.tvWebsiteHint)).check(matches(withText(containsString(SiteLinks.BROWSER_APP.removePrefix("https://").trimEnd('/')))))
    }

    /**
     * The settings dialog reaches its last control in landscape (DEVELOPMENT_PLAN.md §41.2).
     *
     * An AlertDialog does not scroll the view handed to `setView`, so this dialog -- taller than a
     * landscape window -- used to end at "Wipe remembered speakers", with the dimming, loudness and
     * chime toggles and the licences button present in the hierarchy but unreachable. [scrollTo]
     * only acts on a view inside a scrolling container, so it fails outright if the dialog goes
     * back to being a plain column.
     */
    @Test
    fun theSettingsDialogScrollsToItsLastControlInLandscape() {
        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

        onView(withId(R.id.action_settings)).perform(click())
        // Each in its own scroll: since §43 the dialog is long enough that the chime toggle and
        // the licences button no longer share a landscape screen, which is the point -- what
        // matters is that every control can be reached, not that any two are visible at once.
        onView(withId(R.id.cbChimeAboveLine)).perform(scrollTo()).check(matches(isDisplayed()))
        onView(withId(R.id.btnOpenSourceLicenses)).perform(scrollTo()).check(matches(isDisplayed()))
    }

    /**
     * Rotation with names already typed into the enrolment tiles (DEVELOPMENT_PLAN.md §41.1).
     *
     * Every tile's name field carries the same `R.id.enrolmentTileName`, and the platform's
     * view-state map is keyed by view id, so a rotation used to give every tile the last tile's
     * text -- and each restore fired the field's watcher, which wrote that one copy into
     * [EnrolmentSession], so the wrong names rode on into the session. Rotates both ways: the
     * landscape layout is a second file (`layout-land/activity_main.xml`), so each direction
     * rebuilds a different hierarchy.
     *
     * [EnrolmentTilesStateTest] pins the same save/restore mechanism on the JVM, where it runs on
     * every `./gradlew test`; this one is the real Activity being torn down and rebuilt.
     */
    @Test
    fun enrolmentNamesStayOnTheirOwnTileAcrossARotation() {
        val typed = listOf("Anna", "Bert", "Cleo")
        activityRule.scenario.onActivity { activity ->
            typed.forEachIndexed { tile, name -> nameField(activity, tile).setText(name) }
        }
        assertNamesOnTiles(typed)
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())

        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
        assertNamesOnTiles(typed)
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())

        rotateTo(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        assertNamesOnTiles(typed)
        assertEquals(mapOf(0 to "Anna", 1 to "Bert", 2 to "Cleo"), EnrolmentSession.names.toMap())
    }

    /**
     * The other half of §41.1: rotating mid-word. The window restores focus by view id, so with every
     * tile's field sharing one id the keyboard used to come back on Speaker 1 and the next letters
     * landed on the wrong person -- a second way for names to end up mushed.
     */
    @Test
    fun theCaretStaysOnTheTileItWasInAcrossARotation() {
        activityRule.scenario.onActivity { activity ->
            nameField(activity, 2).apply {
                setText("Cle")
                requestFocus()
                setSelection(text?.length ?: 0)
            }
        }

        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

        assertEquals(2, awaitFocusedTile())
    }

    /** The tiles are session-only state (§34.4) and live in a process-wide object, so a test that
     * types into them has to leave them as it found them for the rest of the suite. */
    @After
    fun clearEnrolmentSession() {
        EnrolmentSession.clearAll()
    }

    private fun nameField(activity: MainActivity, tile: Int): AppCompatEditText =
        activity.findViewById<EnrolmentTilesView>(R.id.enrolmentTiles)
            .getChildAt(tile)
            .findViewById(R.id.enrolmentTileName)

    private fun assertNamesOnTiles(expected: List<String>) {
        activityRule.scenario.onActivity { activity ->
            assertEquals(expected, expected.indices.map { nameField(activity, it).text.toString() })
        }
    }

    /** The focused tile, once the view has claimed focus back from the window's own pass (§41) --
     * that happens in a posted message, so a single read right after the rotation is too early. */
    private fun awaitFocusedTile(): Int {
        val deadline = SystemClock.uptimeMillis() + 10_000
        var focused = -1
        while (SystemClock.uptimeMillis() < deadline) {
            activityRule.scenario.onActivity { activity ->
                val tiles = activity.findViewById<EnrolmentTilesView>(R.id.enrolmentTiles)
                focused = (0 until tiles.childCount).firstOrNull { nameField(activity, it).hasFocus() } ?: -1
            }
            if (focused >= 0) return focused
            SystemClock.sleep(100)
        }
        return focused
    }

    /**
     * Asks for [orientation] and waits for an Activity that is actually in [expectedOrientation]:
     * the recreation is asynchronous, and reading the tiles too early would read the old hierarchy
     * and pass whatever the new one does.
     */
    private fun rotateTo(orientation: Int, expectedOrientation: Int) {
        activityRule.scenario.onActivity { it.requestedOrientation = orientation }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var settled = false
            activityRule.scenario.onActivity { activity ->
                settled = activity.resources.configuration.orientation == expectedOrientation &&
                    activity.findViewById<EnrolmentTilesView>(R.id.enrolmentTiles).childCount > 0
            }
            if (settled) return
            SystemClock.sleep(100)
        }
        fail("Activity never reached orientation $expectedOrientation")
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun enableAccessibilityChecks() {
            AccessibilityChecks.enable()
        }
    }
}
