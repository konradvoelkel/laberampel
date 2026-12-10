@file:OptIn(ExperimentalTestApi::class)

package com.example.laberampel

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bare-minimum coverage for MainActivity's static UI (DEVELOPMENT_PLAN.md §10.1), plus the setup
 * screen's survival of a rotation (§41) -- the Espresso suite of the View era, on the Compose test
 * rule since §46. Deliberately does NOT start a capture session -- that pulls in the RECORD_AUDIO
 * permission flow, the foreground service and full ONNX model loading; [MainActivitySessionTest]
 * does that.
 *
 * [enableAccessibilityChecks] runs the Accessibility Test Framework against the composition on
 * every action, so a touch-target-too-small or missing-contentDescription regression fails the
 * build automatically instead of needing a manual TalkBack check -- the same checks Espresso's
 * `AccessibilityChecks.enable()` ran before.
 */
@RunWith(AndroidJUnit4::class)
class MainActivityUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun enableAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private fun string(id: Int, vararg args: Any): String = composeRule.activity.getString(id, *args)

    @Test
    fun mainScreenShowsCoreControlsBeforeAnySessionStarts() {
        composeRule.onNodeWithTag(TestTags.TOOLBAR).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.SETUP_HEADLINE).assertTextEquals(string(R.string.setup_headline))
        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIPS).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.STATUS).assertTextEquals(string(R.string.status_stopped))
        composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.PRIVACY_NOTE).assertTextEquals(string(R.string.privacy_note))
        // Nothing to dismiss before a session has run (DEVELOPMENT_PLAN.md §29.4 W3's "before").
        composeRule.onNodeWithTag(TestTags.NEW_SESSION).assertDoesNotExist()
    }

    @Test
    fun speakerCountChipsCoverTheSupportedRangeAndDefaultToThree() {
        for (count in 2..8) {
            val chip = composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + count, useUnmergedTree = false)
            chip.assert(hasText(count.toString()))
            if (count == 3) chip.assertIsSelected() else chip.assertIsNotSelected()
        }
        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + 9).assertDoesNotExist()
        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + 1).assertDoesNotExist()
    }

    @Test
    fun tappingACountChipSelectsItAndDeselectsTheDefault() {
        composeRule.onNodeWithText("5").performClick()

        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + 5).assertIsSelected()
        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + 3).assertIsNotSelected()
    }

    @Test
    fun settingsDialogOpensAndCancelDismissesIt() {
        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()

        composeRule.onNodeWithTag(TestTags.SETTINGS_VAD_GROUP).assertIsDisplayed()
        // The body scrolls (§41.2); on a small screen the knob starts below the fold.
        composeRule.onNodeWithTag(TestTags.SETTINGS_KNOB).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.settings_cancel)).performClick()
        composeRule.onNodeWithText(string(R.string.settings_threshold_label)).assertDoesNotExist()
    }

    /**
     * The one link out of the app (DEVELOPMENT_PLAN.md §43): the site, and the browser version
     * named next to it. Checks the control is reachable and labelled -- the button carries its own
     * content description because "Open laberampel.de" read aloud does not say that it leaves the
     * app -- and that the copy still names the address [SiteLinks.BROWSER_APP] points at.
     *
     * Does not tap it: that would hand the screen to a browser mid-suite (§43 has why the app
     * cannot even ask whether one exists).
     */
    @Test
    fun theSettingsDialogOffersTheWebsiteAndNamesTheBrowserVersion() {
        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()

        composeRule.onNodeWithTag(TestTags.SETTINGS_WEBSITE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.SETTINGS_WEBSITE)
            .assertContentDescriptionEquals(string(R.string.settings_open_website_description))
        val hint = composeRule.onNodeWithTag(TestTags.SETTINGS_WEBSITE_HINT).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text)!!.joinToString { it.text }
        assertTrue(hint, hint.contains(SiteLinks.BROWSER_APP.removePrefix("https://").trimEnd('/')))
    }

    /**
     * The settings dialog reaches its last control in landscape (DEVELOPMENT_PLAN.md §41.2): the
     * dialog is taller than a landscape window, so the body must scroll -- [performScrollTo] fails
     * outright if the control is not inside a scrolling container.
     */
    @Test
    fun theSettingsDialogScrollsToItsLastControlInLandscape() {
        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()
        // Each in its own scroll: the chime toggle and the licences button no longer share a
        // landscape screen, which is the point -- every control can be reached, not that any two
        // are visible at once.
        composeRule.onNodeWithTag(TestTags.SETTINGS_CHIME).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(TestTags.SETTINGS_LICENSES).performScrollTo().assertIsDisplayed()
    }

    /**
     * Rotation with names already typed into the enrolment tiles (DEVELOPMENT_PLAN.md §41.1): each
     * name has to come back on its own tile, and [EnrolmentSession] has to agree. Rotates both
     * ways, since portrait and landscape are two different compositions.
     *
     * [EnrolmentTilesStateTest] pins the same state holder on the JVM; this one is the real
     * Activity being torn down and rebuilt.
     */
    @Test
    fun enrolmentNamesStayOnTheirOwnTileAcrossARotation() {
        val typed = listOf("Anna", "Bert", "Cleo")
        typed.forEachIndexed { tile, name -> composeRule.onNodeWithTag(TestTags.ENROLMENT_TILE_NAME + tile).performTextInput(name) }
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
     * The other half of §41.1: rotating mid-word. The keyboard has to come back on the tile the
     * person was typing in, not on Speaker 1.
     */
    @Test
    fun theCaretStaysOnTheTileItWasInAcrossARotation() {
        composeRule.onNodeWithTag(TestTags.ENROLMENT_TILE_NAME + 2).performTextInput("Cle")
        composeRule.onNodeWithTag(TestTags.ENROLMENT_TILE_NAME + 2).assertIsFocused()

        rotateTo(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

        // Focus is claimed back once the new composition is up, so give it a moment.
        waitThroughActivityChange {
            composeRule.onAllNodesWithTag(TestTags.ENROLMENT_TILE_NAME + 2).fetchSemanticsNodes()
                .firstOrNull()?.config?.getOrNull(SemanticsProperties.Focused) == true
        }
        composeRule.onNodeWithTag(TestTags.ENROLMENT_TILE_NAME + 2).assertIsFocused()
    }

    /**
     * The menus are untested surface in every one of these apps (playbook §3.7): the overflow's
     * one entry opens the rationale page, the people icon the notice for the room. Each is a
     * second Activity; the Compose rule sees every composition in the process, and each screen's
     * own up button brings the main screen back. Not `Espresso.pressBack()`: it first waits ten
     * seconds for a root with window focus, and on CI's headless emulator the second Activity's
     * window never got one (§52, 2026-10-08, with the §51 commit that had passed the night
     * before), while the Compose click dispatches to the view directly.
     */
    @Test
    fun theOverflowOpensTheRationalePageAndThePeopleIconTheNoticeForTheRoom() {
        composeRule.onNodeWithContentDescription(string(R.string.more_options)).performClick()
        composeRule.onNodeWithText(string(R.string.rationale_title)).performClick()
        waitThroughActivityChange { composeRule.onAllNodesWithText(string(R.string.rationale_title)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithContentDescription(string(R.string.navigate_up)).assertIsDisplayed().performClick()
        waitThroughActivityChange { composeRule.onAllNodesWithTag(TestTags.SETUP_HEADLINE).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag(TestTags.SETUP_HEADLINE).assertIsDisplayed()

        composeRule.onNodeWithContentDescription(string(R.string.for_the_room_title)).performClick()
        waitThroughActivityChange { composeRule.onAllNodesWithText(string(R.string.for_the_room_headline)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithContentDescription(string(R.string.navigate_up)).assertIsDisplayed().performClick()
        waitThroughActivityChange { composeRule.onAllNodesWithTag(TestTags.SETUP_HEADLINE).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag(TestTags.SETUP_HEADLINE).assertIsDisplayed()
    }

    /**
     * The negative control for [waitThroughActivityChange] (DEVELOPMENT_PLAN.md §56): the race it
     * exists for cannot be summoned on demand -- it needs the process to be between two
     * compositions at the moment the predicate is sampled -- so the predicate stands in for it
     * here. Both halves matter. The gap has to be retried, or the flake is back; and an exception
     * that is not the gap has to come through, or a genuinely broken screen turns into a
     * ten-second timeout that names no cause.
     */
    @Test
    fun waitingThroughAnActivityChangeToleratesTheGapAndNothingElse() {
        var attempts = 0
        waitThroughActivityChange {
            attempts++
            if (attempts < 3) throw IllegalStateException("No compose hierarchies found in the app")
            true
        }
        assertEquals(3, attempts)

        val escaped = runCatching {
            waitThroughActivityChange { throw IllegalArgumentException("not the gap") }
        }.exceptionOrNull()
        assertTrue("an exception that is not the gap must fail the test", escaped is IllegalArgumentException)
    }

    /**
     * What TalkBack gets from the knob (§19, §46): a range of 0 to 100 percent at the stored
     * threshold, adjustable through the set-progress action, with the spoken value following.
     * Not running, so the turn stays a draft -- Cancel leaves the stored threshold alone.
     */
    @Test
    fun theKnobReadsAsARangeAndTakesASetProgressForTalkBack() {
        val stored = AppSettings(composeRule.activity).clusteringThreshold
        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()

        composeRule.onNodeWithTag(TestTags.SETTINGS_KNOB).performScrollTo()
            .assert(hasProgressBarRangeInfo(ProgressBarRangeInfo(stored * 100f, 0f..100f)))
            .assertContentDescriptionEquals(string(R.string.rotary_knob_value_description, (stored * 100).toInt()))

        composeRule.onNodeWithTag(TestTags.SETTINGS_KNOB).performSemanticsAction(SemanticsActions.SetProgress) { check(it(55f)) { "SetProgress refused 55" } }

        composeRule.onNodeWithTag(TestTags.SETTINGS_KNOB)
            .assert(hasProgressBarRangeInfo(ProgressBarRangeInfo(55f, 0f..100f)))
            .assertContentDescriptionEquals(string(R.string.rotary_knob_value_description, 55))

        composeRule.onNodeWithText(string(R.string.settings_cancel)).performClick()
        assertEquals(stored, AppSettings(composeRule.activity).clusteringThreshold, 1e-6f)
    }

    /** The tiles are session-only state (§34.4) and live in a process-wide object, so a test that
     * types into them has to leave them as it found them for the rest of the suite. */
    @After
    fun clearEnrolmentSession() {
        EnrolmentSession.clearAll()
    }

    private fun assertNamesOnTiles(expected: List<String>) {
        expected.forEachIndexed { tile, name ->
            composeRule.onNodeWithTag(TestTags.ENROLMENT_TILE_NAME + tile).assert(hasText(name))
        }
    }

    /**
     * Asks for [orientation] and waits for an Activity that is actually in [expectedOrientation]:
     * the recreation is asynchronous, and reading the tiles too early would read the old
     * composition and pass whatever the new one does.
     */
    /**
     * `waitUntil` for a condition that an Activity change has to settle first: the menu entries
     * open a second Activity, a rotation recreates this one.
     *
     * Compose's test API looks at every composition in the process, and between two Activities
     * there is a moment with none at all. `fetchSemanticsNodes()` then throws
     * IllegalStateException("No compose hierarchies found in the app") instead of returning an
     * empty list, and `waitUntil` retries only a predicate that returns false -- a throw goes
     * straight through and fails the test. That gap is normally far too short to be sampled; CI
     * hit it on 2026-11-10 on an emulator that was struggling with its GL stack (DEVELOPMENT_PLAN.md
     * §56). So here, and only here, the gap counts as "not yet", exactly like a node that has not
     * composed. Nothing else is swallowed -- any other exception still fails the test, and
     * [waitingThroughAnActivityChangeToleratesTheGapAndNothingElse] holds both halves of that.
     */
    private fun waitThroughActivityChange(condition: () -> Boolean) {
        composeRule.waitUntil(10_000) {
            try {
                condition()
            } catch (noHierarchyRightNow: IllegalStateException) {
                false
            }
        }
    }

    private fun rotateTo(orientation: Int, expectedOrientation: Int) {
        composeRule.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
        composeRule.waitUntil(10_000) {
            composeRule.activity.resources.configuration.orientation == expectedOrientation
        }
        composeRule.waitForIdle()
    }
}
