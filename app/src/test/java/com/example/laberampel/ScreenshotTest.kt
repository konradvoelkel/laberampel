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
import org.junit.Rule
import org.junit.Test

/**
 * Paparazzi screenshot matrix (DEVELOPMENT_PLAN.md §10.1, §46.5): JVM-only rendering via
 * layoutlib, no emulator/device involved, so it runs on every `./gradlew test`. Since §46 the
 * subjects are composables: the main screen in its empty setup state through a fixed
 * [PreviewMainModel] instead of an inflated layout, the two dialog bodies, the share ring and the
 * colour picker's grid -- the same five subjects as before, light and dark.
 *
 * Split into a light and a dark subclass, each with exactly one [Paparazzi] JUnit rule -- running
 * two rule instances against the same test method would install two layoutlib environments at
 * once, which Paparazzi doesn't support.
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

private fun Paparazzi.snapshotThemed(dark: Boolean, content: @Composable () -> Unit) {
    snapshot { LaberampelTheme(darkTheme = dark) { content() } }
}

private fun Paparazzi.matrix(dark: Boolean, subject: Subject) {
    val model = PreviewMainModel(context)
    when (subject) {
        Subject.MAIN -> snapshotThemed(dark) { MainScreen(model, noMainScreenActions) }
        Subject.SETTINGS -> snapshotThemed(dark) {
            DialogSurface {
                SettingsDialogBody(
                    vm = model,
                    actions = noMainScreenActions,
                    draftVadMode = model.vadMode.name,
                    onVadMode = {},
                    draftKnob = model.clusteringThreshold,
                    onKnob = {},
                )
            }
        }
        Subject.RENAME -> snapshotThemed(dark) {
            DialogSurface { RenameSpeakerDialogBody(model, slot = 0, field = TextFieldValue("", TextRange.Zero), onFieldChange = {}) }
        }
        Subject.RING -> snapshotThemed(dark) { Surface { SampleRing(model) } }
        // The in-house colour picker's grid (§34.7) with the third swatch selected.
        Subject.PICKER -> snapshotThemed(dark) { Surface { SpeakerColorGrid(selectedColor = model.speakerColor(2), onPicked = {}) } }
    }
}

private enum class Subject { MAIN, SETTINGS, RENAME, RING, PICKER }

class ScreenshotLightTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = WINDOW_THEME)

    @Test fun mainScreenEmptyState() = paparazzi.matrix(dark = false, Subject.MAIN)
    @Test fun settingsDialog() = paparazzi.matrix(dark = false, Subject.SETTINGS)
    @Test fun renameSpeakerDialog() = paparazzi.matrix(dark = false, Subject.RENAME)
    @Test fun shareRing() = paparazzi.matrix(dark = false, Subject.RING)
    @Test fun colorPickerDialog() = paparazzi.matrix(dark = false, Subject.PICKER)
}

class ScreenshotDarkTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6.copy(nightMode = NightMode.NIGHT), theme = WINDOW_THEME)

    @Test fun mainScreenEmptyState() = paparazzi.matrix(dark = true, Subject.MAIN)
    @Test fun settingsDialog() = paparazzi.matrix(dark = true, Subject.SETTINGS)
    @Test fun renameSpeakerDialog() = paparazzi.matrix(dark = true, Subject.RENAME)
    @Test fun shareRing() = paparazzi.matrix(dark = true, Subject.RING)
    @Test fun colorPickerDialog() = paparazzi.matrix(dark = true, Subject.PICKER)
}
