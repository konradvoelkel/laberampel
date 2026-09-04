package com.example.laberampel

import android.Manifest
import android.os.Build
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.hamcrest.CoreMatchers.not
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

    private companion object {
        fun requiredPermissions(): List<String> = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
