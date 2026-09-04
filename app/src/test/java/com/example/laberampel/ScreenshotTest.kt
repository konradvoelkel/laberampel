package com.example.laberampel

import android.view.LayoutInflater
import android.view.ViewGroup
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test

/**
 * Paparazzi screenshot matrix (DEVELOPMENT_PLAN.md §10.1, last open item): JVM-only rendering via
 * layoutlib, no emulator/device involved, so it runs on every `./gradlew test`.
 *
 * Deliberately snapshots the static XML layouts directly rather than launching [MainActivity]
 * itself: the Activity binds to [AudioCaptureService] and builds its speaker-row views
 * programmatically at runtime, neither of which is meaningful in Paparazzi's headless JVM
 * environment (no real Service, no AudioRecord). [MainActivityUiTest] already covers the
 * Activity's real, wired-up behavior on-device; these classes cover the same static screens
 * Espresso does, but pixel-for-pixel across light/dark theme instead of just view-presence
 * assertions.
 *
 * Split into a light and a dark subclass, each with exactly one [Paparazzi] JUnit rule -- running
 * two rule instances against the same test method would install two layoutlib environments at
 * once, which Paparazzi doesn't support.
 *
 * First run (or after a deliberate visual change) needs `./gradlew recordPaparazziDebug` to
 * (re)generate the golden images under `src/test/snapshots/`; `./gradlew verifyPaparazziDebug`
 * (part of the normal `test` task) then diffs future runs against those goldens.
 */
private fun inflate(paparazzi: Paparazzi, layoutResId: Int): ViewGroup =
    LayoutInflater.from(paparazzi.context).inflate(layoutResId, null) as ViewGroup

class ScreenshotLightTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "Theme.Laberampel")

    @Test
    fun mainScreenEmptyState() {
        paparazzi.snapshot(inflate(paparazzi, R.layout.activity_main))
    }

    @Test
    fun settingsDialog() {
        paparazzi.snapshot(inflate(paparazzi, R.layout.dialog_settings))
    }

    @Test
    fun renameSpeakerDialog() {
        paparazzi.snapshot(inflate(paparazzi, R.layout.dialog_rename_speaker))
    }
}

class ScreenshotDarkTest {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(nightMode = NightMode.NIGHT),
        theme = "Theme.Laberampel",
    )

    @Test
    fun mainScreenEmptyState() {
        paparazzi.snapshot(inflate(paparazzi, R.layout.activity_main))
    }

    @Test
    fun settingsDialog() {
        paparazzi.snapshot(inflate(paparazzi, R.layout.dialog_settings))
    }

    @Test
    fun renameSpeakerDialog() {
        paparazzi.snapshot(inflate(paparazzi, R.layout.dialog_rename_speaker))
    }
}
