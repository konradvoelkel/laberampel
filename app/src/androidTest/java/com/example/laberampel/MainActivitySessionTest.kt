package com.example.laberampel

import android.Manifest
import android.os.Build
import android.view.View
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.hamcrest.CoreMatchers.not
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The two DEVELOPMENT_PLAN.md §10.1 items [MainActivityUiTest] deliberately left open: a
 * real-session test and rotation/config-change survival.
 *
 * RECORD_AUDIO (and POST_NOTIFICATIONS on API 33+) are pre-granted via [GrantPermissionRule], so
 * starting a session here exercises the real [AudioCaptureService] -- real [VadSilero], real
 * [TitaNetEmbedder], the emulator/device's actual mic input (silence or otherwise) -- not a mock,
 * same spirit as [PrivacyStorageAuditTest].
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySessionTest {

    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        *requiredPermissions().toTypedArray(),
    )

    @get:Rule
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun startingAndStoppingARealSessionUpdatesStatusAndButton() {
        onView(withId(R.id.tvStatus)).check(matches(withText(R.string.status_stopped)))
        onView(withId(R.id.btnRecord)).check(matches(withText(R.string.record)))

        onView(withId(R.id.btnRecord)).perform(click())

        // No permission dialog to click through (pre-granted), so the button flips to "Stop" as
        // soon as AudioCaptureService binds, and status leaves "stopped" once the first VAD frame
        // is processed -- asserted as "not stopped" rather than a specific listening_* string
        // since real mic input (silence vs. noise) determines which of the two it lands on.
        onView(withId(R.id.btnRecord)).check(matches(withText(R.string.stop)))
        onView(withId(R.id.tvStatus)).check(matches(not(withText(R.string.status_stopped))))

        onView(withId(R.id.btnRecord)).perform(click())

        onView(withId(R.id.btnRecord)).check(matches(withText(R.string.record)))
        onView(withId(R.id.tvStatus)).check(matches(withText(R.string.status_stopped)))
    }

    /**
     * Regression test for a real bug this session's rotation-survival work found: MainActivity
     * has no `android:configChanges` override, so a rotation fully recreates it, and -- before
     * MainActivity.onSaveInstanceState was added -- speakerCount (and, not exercised directly
     * here since it needs a live session to populate, speakerNames/lastKnownDurations) silently
     * reset to their defaults on every rotation instead of surviving it.
     */
    @Test
    fun rotationSurvivesTheSelectedSpeakerCount() {
        onView(withId(R.id.btnSpeakerCountPlus)).perform(click())
        onView(withId(R.id.btnSpeakerCountPlus)).perform(click())
        onView(withId(R.id.tvSpeakerCount)).check(matches(withText("5")))

        activityRule.scenario.recreate()

        onView(withId(R.id.tvSpeakerCount)).check(matches(withText("5")))
    }

    /**
     * DEVELOPMENT_PLAN.md §19: the clustering threshold now applies live to a running session
     * instead of only at the next session start, and Settings must actually be reachable while
     * running for that to matter at all (it used to be disabled outright). Doesn't reach into
     * [AudioCaptureService]'s internals to confirm the push landed -- that would need a test-only
     * accessor added purely for this -- but does confirm the two externally-observable halves of
     * the live-apply code path: the menu item is enabled and the dialog's threshold change is
     * persisted immediately (not gated behind Save the way it still is when nothing is running).
     */
    @Test
    fun settingsIsReachableWhileRunningAndTheThresholdKnobAppliesImmediately() {
        onView(withId(R.id.btnRecord)).perform(click())
        onView(withId(R.id.btnRecord)).check(matches(withText(R.string.stop)))

        onView(withId(R.id.action_settings)).check(matches(isEnabled())).perform(click())
        onView(withId(R.id.rgVadMode)).check(matches(not(isEnabled())))
        onView(withId(R.id.knobThreshold)).check(matches(isEnabled()))

        onView(withId(R.id.knobThreshold)).perform(setKnobValue(0.75f))
        onView(withText(R.string.settings_cancel)).perform(click())

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(
            "expected the knob change to persist immediately while running, not only on Save",
            0.75f,
            AppSettings(context).clusteringThreshold,
            1e-6f,
        )

        onView(withId(R.id.btnRecord)).perform(click())
        onView(withId(R.id.btnRecord)).check(matches(withText(R.string.record)))
    }

    private fun setKnobValue(value: Float): ViewAction = object : ViewAction {
        override fun getConstraints() = isAssignableFrom(RotaryKnobView::class.java)
        override fun getDescription() = "set RotaryKnobView.value directly"
        override fun perform(uiController: UiController, view: View) {
            (view as RotaryKnobView).value = value
            uiController.loopMainThreadUntilIdle()
        }
    }

    private companion object {
        fun requiredPermissions(): List<String> = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
