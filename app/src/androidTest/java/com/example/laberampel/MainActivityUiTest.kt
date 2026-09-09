package com.example.laberampel

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.accessibility.AccessibilityChecks
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.hamcrest.CoreMatchers.not
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Bare-minimum Espresso coverage for MainActivity's static UI (DEVELOPMENT_PLAN.md §10.1).
 * Deliberately does NOT start a capture session -- that pulls in the RECORD_AUDIO permission
 * flow, the foreground service, and full ONNX model loading, a heavier and more flake-prone test
 * left for later (see §10.1's remaining items: rotation/config-change survival, Paparazzi
 * screenshots).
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

    companion object {
        @JvmStatic
        @BeforeClass
        fun enableAccessibilityChecks() {
            AccessibilityChecks.enable()
        }
    }
}
