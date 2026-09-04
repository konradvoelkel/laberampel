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
        onView(withId(R.id.tvSpeakerCount)).check(matches(withText("3")))
        onView(withId(R.id.tvStatus)).check(matches(withText(R.string.status_stopped)))
        onView(withId(R.id.btnRecord)).check(matches(isDisplayed()))
        onView(withId(R.id.tvPrivacyNote)).check(matches(withText(R.string.privacy_note)))
    }

    @Test
    fun speakerCountStepperIncrementsAndDecrementsWithinBounds() {
        onView(withId(R.id.btnSpeakerCountPlus)).perform(click())
        onView(withId(R.id.tvSpeakerCount)).check(matches(withText("4")))

        onView(withId(R.id.btnSpeakerCountMinus)).perform(click())
        onView(withId(R.id.btnSpeakerCountMinus)).perform(click())
        onView(withId(R.id.tvSpeakerCount)).check(matches(withText("2")))
    }

    @Test
    fun settingsDialogOpensAndCancelDismissesIt() {
        onView(withId(R.id.action_settings)).perform(click())

        onView(withId(R.id.rgVadMode)).check(matches(isDisplayed()))
        onView(withId(R.id.sliderThreshold)).check(matches(isDisplayed()))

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
