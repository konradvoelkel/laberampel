package com.example.laberampel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Paparazzi screenshot matrix (DEVELOPMENT_PLAN.md §10.1, §46.5, §49): JVM-only rendering via
 * layoutlib, no emulator/device involved, so it runs on every `./gradlew test`. Every subject is a
 * composable rendered through [PreviewMainModel] in a scenario: the setup screen, a running list
 * with the hints a session can raise, its summary, the table view's ring, the level-only meter,
 * the three dialog bodies (settings, rename -- plain and for a remembered speaker -- consent), and
 * the ring and the picker on their own. Light and dark on a Pixel 6 portrait; the setup screen and
 * the ring also in landscape, the tabletop orientation (§34.7).
 *
 * One [Paparazzi] rule per class: two rule instances against the same method would install two
 * layoutlib environments at once, which Paparazzi doesn't support.
 *
 * After a deliberate visual change run `./gradlew recordPaparazziDebug` to re-record the goldens
 * under `src/test/snapshots/`; `./gradlew verifyPaparazziDebug` (part of `test`) diffs against them.
 */
private const val WINDOW_THEME = "android:Theme.Material.Light.NoActionBar"

/** What a dialog body looks like on its surface, without the dialog window Paparazzi cannot show. */
@Composable
private fun DialogSurface(content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(24.dp)) { content() }
    }
}

/** The share ring (§34.7) with a fixed four-slot session: shares, turn ticks, one current arc. */
@Composable
private fun SampleRing(model: PreviewMainModel) {
    ShareRing(
        slices = listOf(
            RingSlice(0, 0.42f, model.speakerColor(0), turns = 12, isCurrent = false),
            RingSlice(1, 0.28f, model.speakerColor(1), turns = 7, isCurrent = true),
            RingSlice(2, 0.20f, model.speakerColor(2), turns = 3, isCurrent = false),
            RingSlice(3, 0.10f, model.speakerColor(3), turns = 1, isCurrent = false),
        ),
        contentDescription = "",
    )
}

private enum class Subject { MAIN_EMPTY, MAIN_RUNNING, MAIN_SUMMARY, MAIN_RING, MAIN_LEVEL, SETTINGS, RENAME, RENAME_REMEMBERED, CONSENT, RING, PICKER }

private fun Paparazzi.matrix(dark: Boolean, subject: Subject) {
    val model = PreviewMainModel(AndroidStrings(context))
    val themed: (@Composable () -> Unit) -> Unit = { content -> snapshot { LaberampelTheme(darkTheme = dark) { content() } } }
    when (subject) {
        Subject.MAIN_EMPTY -> themed { MainScreen(model, noMainScreenActions) }
        Subject.MAIN_RUNNING -> themed { MainScreen(model.apply { runningList() }, noMainScreenActions) }
        Subject.MAIN_SUMMARY -> themed { MainScreen(model.apply { summary() }, noMainScreenActions) }
        Subject.MAIN_RING -> themed { MainScreen(model.apply { runningRing() }, noMainScreenActions) }
        Subject.MAIN_LEVEL -> themed { MainScreen(model.apply { runningLevelOnly() }, noMainScreenActions) }
        Subject.SETTINGS -> themed {
            DialogSurface {
                SettingsDialogBody(
                    vm = model,
                    actions = noMainScreenActions,
                    draftVadMode = model.settings.vadSensitivity.name,
                    onVadMode = {},
                    draftKnob = model.settings.clusteringThreshold,
                    onKnob = {},
                )
            }
        }
        Subject.RENAME -> themed {
            DialogSurface { RenameSpeakerDialogBody(model, slot = 0, field = TextFieldValue("", TextRange.Zero), onFieldChange = {}) }
        }
        Subject.RENAME_REMEMBERED -> themed {
            model.threeVoices()
            model.speakers.profileIdsBySlot[0] = "remembered"
            DialogSurface { RenameSpeakerDialogBody(model, slot = 0, field = TextFieldValue("Anna", TextRange(4)), onFieldChange = {}) }
        }
        Subject.CONSENT -> themed { DialogSurface { RememberSpeakerConsentBody(name = "Anna", agreed = true, onAgreedChange = {}) } }
        Subject.RING -> themed { Surface { SampleRing(model) } }
        // The in-house colour picker's grid (§34.7) with the third swatch selected.
        Subject.PICKER -> themed { Surface { SpeakerColorGrid(selectedColor = model.speakerColor(2), onPicked = {}) } }
    }
}

/** The scenarios touch the process-wide [EnrolmentSession] only through the tiles, which these
 * snapshots never type into; cleared anyway so no test can hand the next one a name. */
abstract class ScreenshotBase {
    @Before
    @After
    fun clearEnrolmentSession() {
        EnrolmentSession.clearAll()
    }
}

class ScreenshotLightTest : ScreenshotBase() {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = WINDOW_THEME)

    @Test fun mainScreenEmptyState() = paparazzi.matrix(dark = false, Subject.MAIN_EMPTY)
    @Test fun mainScreenRunningList() = paparazzi.matrix(dark = false, Subject.MAIN_RUNNING)
    @Test fun mainScreenSummary() = paparazzi.matrix(dark = false, Subject.MAIN_SUMMARY)
    @Test fun mainScreenRunningRing() = paparazzi.matrix(dark = false, Subject.MAIN_RING)
    @Test fun mainScreenLevelOnlyRunning() = paparazzi.matrix(dark = false, Subject.MAIN_LEVEL)
    @Test fun settingsDialog() = paparazzi.matrix(dark = false, Subject.SETTINGS)
    @Test fun renameSpeakerDialog() = paparazzi.matrix(dark = false, Subject.RENAME)
    @Test fun renameSpeakerDialogRemembered() = paparazzi.matrix(dark = false, Subject.RENAME_REMEMBERED)
    @Test fun consentDialog() = paparazzi.matrix(dark = false, Subject.CONSENT)
    @Test fun shareRing() = paparazzi.matrix(dark = false, Subject.RING)
    @Test fun colorPickerDialog() = paparazzi.matrix(dark = false, Subject.PICKER)
}

class ScreenshotDarkTest : ScreenshotBase() {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6.copy(nightMode = NightMode.NIGHT), theme = WINDOW_THEME)

    @Test fun mainScreenEmptyState() = paparazzi.matrix(dark = true, Subject.MAIN_EMPTY)
    @Test fun mainScreenRunningList() = paparazzi.matrix(dark = true, Subject.MAIN_RUNNING)
    @Test fun mainScreenSummary() = paparazzi.matrix(dark = true, Subject.MAIN_SUMMARY)
    @Test fun mainScreenRunningRing() = paparazzi.matrix(dark = true, Subject.MAIN_RING)
    @Test fun mainScreenLevelOnlyRunning() = paparazzi.matrix(dark = true, Subject.MAIN_LEVEL)
    @Test fun settingsDialog() = paparazzi.matrix(dark = true, Subject.SETTINGS)
    @Test fun renameSpeakerDialog() = paparazzi.matrix(dark = true, Subject.RENAME)
    @Test fun renameSpeakerDialogRemembered() = paparazzi.matrix(dark = true, Subject.RENAME_REMEMBERED)
    @Test fun consentDialog() = paparazzi.matrix(dark = true, Subject.CONSENT)
    @Test fun shareRing() = paparazzi.matrix(dark = true, Subject.RING)
    @Test fun colorPickerDialog() = paparazzi.matrix(dark = true, Subject.PICKER)
}

/** Landscape, the tabletop orientation: the setup column beside the list, and the ring (§34.7). */
class ScreenshotLandscapeTest : ScreenshotBase() {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(orientation = ScreenOrientation.LANDSCAPE),
        theme = WINDOW_THEME,
    )

    @Test fun mainScreenEmptyState() = paparazzi.matrix(dark = false, Subject.MAIN_EMPTY)
    @Test fun mainScreenRunningRing() = paparazzi.matrix(dark = false, Subject.MAIN_RING)
}
