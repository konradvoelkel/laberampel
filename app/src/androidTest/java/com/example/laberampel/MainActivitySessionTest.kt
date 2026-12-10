@file:OptIn(ExperimentalTestApi::class)

package com.example.laberampel

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The two DEVELOPMENT_PLAN.md §10.1 items [MainActivityUiTest] deliberately leaves open: a
 * real-session test and rotation/config-change survival.
 *
 * RECORD_AUDIO (and POST_NOTIFICATIONS on API 33+) are pre-granted via [GrantPermissionRule], so
 * starting a session here exercises the real [AudioCaptureService] -- real [VadSilero], real
 * [SpeakerEmbedder], the emulator/device's actual mic input (silence or otherwise) -- not a mock,
 * same spirit as [PrivacyStorageAuditTest].
 */
@RunWith(AndroidJUnit4::class)
class MainActivitySessionTest {

    @get:Rule
    val permissionRule: GrantPermissionRule = GrantPermissionRule.grant(
        *requiredPermissions().toTypedArray(),
    )

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun string(id: Int): String = composeRule.activity.getString(id)

    /** The button flips once the service has bound, which is a moment after the tap. */
    private fun awaitRecordButton(label: Int) {
        try {
            composeRule.waitUntilExactlyOneExists(hasTestTag(TestTags.RECORD_BUTTON) and hasContentDescription(string(label)), 15_000)
        } catch (e: ComposeTimeoutException) {
            // What the button actually says, in the failure instead of in a guess.
            composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).printToLog("RecordButton")
            composeRule.onNodeWithTag(TestTags.RECORD_BUTTON, useUnmergedTree = true).printToLog("RecordButtonUnmerged")
            composeRule.onNodeWithTag(TestTags.STATUS).printToLog("Status")
            throw e
        }
    }

    /** A session left running by a failed case would hide the setup screen from the next one. */
    @After
    fun stopAnyRunningSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.stopService(Intent(context, AudioCaptureService::class.java))
    }

    @Test
    fun startingAndStoppingARealSessionUpdatesStatusAndButton() {
        composeRule.onNodeWithTag(TestTags.STATUS).assertTextEquals(string(R.string.status_stopped))
        composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).assertContentDescriptionEquals(string(R.string.record))

        composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).performClick()

        // No permission dialog to click through (pre-granted), so the button flips to "Stop" as
        // soon as AudioCaptureService binds; the status leaves "stopped" with it -- asserted as
        // "not stopped" rather than a specific string, since real mic input (silence vs. noise)
        // and the capture health decide which one it lands on.
        awaitRecordButton(R.string.stop)
        composeRule.onNodeWithTag(TestTags.STATUS).assert(!hasText(string(R.string.status_stopped)))

        composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).performClick()

        awaitRecordButton(R.string.record)
        composeRule.onNodeWithTag(TestTags.STATUS).assertTextEquals(string(R.string.status_stopped))
    }

    /**
     * Regression test for a real bug the first rotation-survival work found: a rotation fully
     * recreates the Activity, and the selected count used to silently reset to its default. It
     * now lives in [MainViewModel], which outlives the Activity; `recreate()` is the deterministic
     * way to exercise exactly that path.
     */
    @Test
    fun rotationSurvivesTheSelectedSpeakerCount() {
        composeRule.onNodeWithText("5").performClick()
        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + 5).assertIsSelected()

        composeRule.activityRule.scenario.recreate()

        composeRule.onNodeWithTag(TestTags.SPEAKER_COUNT_CHIP + 5).assertIsSelected()
    }

    /**
     * DEVELOPMENT_PLAN.md §19: the clustering threshold applies live to a running session, and
     * Settings must be reachable while running for that to matter. Confirms the two
     * externally-observable halves of the live-apply path: the VAD choice is disabled while the
     * knob is not, and the knob's change is persisted immediately (not gated behind Save the way it
     * still is when nothing is running). The knob is turned the way TalkBack turns it, through its
     * range semantics.
     */
    @Test
    fun settingsIsReachableWhileRunningAndTheThresholdKnobAppliesImmediately() {
        composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).performClick()
        awaitRecordButton(R.string.stop)

        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).assertIsEnabled().performClick()
        composeRule.onNodeWithText(string(R.string.settings_vad_normal)).assertIsNotEnabled()
        composeRule.onNodeWithTag(TestTags.SETTINGS_KNOB).assertIsEnabled()

        composeRule.onNodeWithTag(TestTags.SETTINGS_KNOB).performSemanticsAction(SemanticsActions.SetProgress) { check(it(75f)) { "SetProgress refused 75" } }
        composeRule.onNodeWithText(string(R.string.settings_cancel)).performClick()

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(
            "expected the knob change to persist immediately while running, not only on Save",
            0.75f,
            AppSettings(context).clusteringThreshold,
            1e-6f,
        )

        composeRule.onNodeWithTag(TestTags.RECORD_BUTTON).performClick()
        awaitRecordButton(R.string.record)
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
