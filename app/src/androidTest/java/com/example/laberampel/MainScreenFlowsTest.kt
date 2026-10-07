package com.example.laberampel

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.konovalov.vad.silero.config.Mode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The dialog flows no emulator can reach through the Activity, because the emulator has no voices
 * to make a speaker card (DEVELOPMENT_PLAN.md §46.7, §49): the real [MainViewModel] on fake
 * settings, store and recorder, a summary with two speakers put into its [SessionState] the way
 * the service would, and [MainScreen] composed on its own. Rename, colour, consent → remember →
 * forget, the settings dialog's three buttons, the table-view toggle, and the level-only block
 * through a [PreviewMainModel] scenario.
 */
@RunWith(AndroidJUnit4::class)
class MainScreenFlowsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var settings: FakeSettings
    private lateinit var store: FakeProfileStore
    private lateinit var vm: MainViewModel

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    /** The real ViewModel after a two-speaker session, on the summary screen. */
    private fun launchSummary() {
        settings = FakeSettings()
        store = FakeProfileStore()
        vm = MainViewModel(MapSavedValues(), settings, store, AndroidStrings(context), FakeEnrolmentRecording(null), classifierAvailable = true)
        vm.session.lastRunMode = SessionMode.VOICES
        vm.session.durations = mapOf(0 to 120_000L, 1 to 60_000L)
        vm.session.centroids = mapOf(0 to FloatArray(4) { 0.5f }, 1 to FloatArray(4) { 0.25f })
        composeRule.setContent { LaberampelTheme { MainScreen(vm, noMainScreenActions) } }
    }

    @After
    fun clearEnrolmentSession() {
        EnrolmentSession.clearAll()
    }

    @Test
    fun aCardOpensTheRenameDialogAndSaveRenamesTheSpeaker() {
        launchSummary()

        composeRule.onNodeWithContentDescription(string(R.string.speaker_rename_content_description, string(R.string.speaker_row_format, 1))).performClick()
        composeRule.onNodeWithTag(TestTags.RENAME_FIELD).performTextInput("Anna")
        composeRule.onNodeWithTag(TestTags.RENAME_SAVE).performClick()

        assertEquals("Anna", vm.speakers.names[0])
        composeRule.onNodeWithContentDescription(string(R.string.speaker_rename_content_description, "Anna")).assertExists()
        composeRule.onNodeWithTag(TestTags.RENAME_FIELD).assertDoesNotExist()
    }

    @Test
    fun theColourPickerSetsTheSpeakersColour() {
        launchSummary()
        val names = context.resources.getStringArray(R.array.speaker_color_names)

        composeRule.onNodeWithContentDescription(string(R.string.speaker_rename_content_description, string(R.string.speaker_row_format, 1))).performClick()
        composeRule.onNodeWithTag(TestTags.RENAME_COLOR).performClick()
        composeRule.onNodeWithContentDescription(names[1]).performClick()

        assertEquals(ContextCompat.getColor(context, R.color.speaker_2), vm.speakers.colors[0])
        // The picker closed itself; the rename dialog is still there.
        composeRule.onNodeWithContentDescription(names[1]).assertDoesNotExist()
        composeRule.onNodeWithTag(TestTags.RENAME_SAVE).assertExists()
    }

    @Test
    fun rememberingNeedsTheConsentBoxAndForgettingRevertsTheSpeaker() {
        launchSummary()

        composeRule.onNodeWithContentDescription(string(R.string.speaker_rename_content_description, string(R.string.speaker_row_format, 1))).performClick()
        composeRule.onNodeWithTag(TestTags.RENAME_FIELD).performTextInput("Anna")
        composeRule.onNodeWithTag(TestTags.RENAME_REMEMBER).performClick()

        // §11.2: Remember stays dead until the box is ticked.
        composeRule.onNodeWithTag(TestTags.CONSENT_CONFIRM).assertIsNotEnabled()
        composeRule.onNodeWithTag(TestTags.CONSENT_CHECKBOX).performScrollTo().performClick()
        composeRule.onNodeWithTag(TestTags.CONSENT_CONFIRM).assertIsEnabled().performClick()

        assertEquals(1, store.count)
        assertEquals("Anna", store.profiles.single().name)
        assertTrue(vm.speakers.profileIdsBySlot.containsKey(0))
        composeRule.onNodeWithTag(TestTags.RENAME_REMEMBER).assertTextEquals(string(R.string.speaker_forget_action))

        composeRule.onNodeWithTag(TestTags.RENAME_REMEMBER).performClick()
        composeRule.onNodeWithTag(TestTags.FORGET_CONFIRM).performClick()

        assertEquals(0, store.count)
        assertNull(vm.speakers.names[0])
        composeRule.onNodeWithTag(TestTags.RENAME_REMEMBER).assertTextEquals(string(R.string.speaker_remember_action))
    }

    @Test
    fun settingsSaveCommitsCancelKeepsAndResetRestores() {
        launchSummary()

        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()
        composeRule.onNodeWithText(string(R.string.settings_vad_aggressive)).performClick()
        composeRule.onNodeWithTag(TestTags.SETTINGS_SAVE).performClick()
        assertEquals(Mode.AGGRESSIVE, settings.vadMode)

        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()
        composeRule.onNodeWithText(string(R.string.settings_vad_very_aggressive)).performClick()
        composeRule.onNodeWithText(string(R.string.settings_cancel)).performClick()
        assertEquals(Mode.AGGRESSIVE, settings.vadMode)

        composeRule.onNodeWithTag(TestTags.ACTION_SETTINGS).performClick()
        composeRule.onNodeWithText(string(R.string.settings_reset)).performClick()
        assertEquals(Mode.NORMAL, settings.vadMode)
        assertEquals(1, settings.resetCalls)
        composeRule.onNodeWithTag(TestTags.SETTINGS_SAVE).assertDoesNotExist()
    }

    @Test
    fun theTableViewToggleShowsTheRingAndBack() {
        launchSummary()
        val ringDescription = listOf(1 to 67, 2 to 33).joinToString("; ") { (n, percent) ->
            string(R.string.ring_description_item, string(R.string.speaker_row_format, n), percent, 0)
        }

        composeRule.onNodeWithContentDescription(string(R.string.action_table_view)).performClick()
        composeRule.onNodeWithContentDescription(ringDescription).performScrollTo().assertExists()

        composeRule.onNodeWithContentDescription(string(R.string.action_list_view)).performClick()
        composeRule.onNodeWithContentDescription(ringDescription).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.speaker_rename_content_description, string(R.string.speaker_row_format, 1))).assertExists()
    }

    @Test
    fun theLevelOnlyBlockShowsTheMeterItsBandAndTheButton() {
        val model = PreviewMainModel(AndroidStrings(context)).apply { runningLevelOnly() }
        composeRule.setContent { LaberampelTheme { MainScreen(model, noMainScreenActions) } }

        // -22 dBFS against the -18 line: inside the "getting loud" band (§34.5).
        composeRule.onNodeWithContentDescription(string(R.string.level_meter_description, string(R.string.level_band_near))).assertExists()
        composeRule.onNodeWithText(string(R.string.level_band_near)).assertExists()
        composeRule.onNodeWithText(string(R.string.level_too_loud_button)).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(-22f, model.settings.tooLoudLineDb, 1e-6f)
    }
}
