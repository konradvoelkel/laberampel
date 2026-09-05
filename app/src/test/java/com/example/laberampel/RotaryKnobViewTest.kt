package com.example.laberampel

import android.view.accessibility.AccessibilityNodeInfo
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Logic coverage for [RotaryKnobView]'s value semantics (DEVELOPMENT_PLAN.md §19) -- the visual
 * side is covered by [ScreenshotLightTest]/[ScreenshotDarkTest]'s `settingsDialog` snapshots, but
 * neither of those exercises the setter's clamping or change-notification behavior.
 *
 * Needs a real Android `Context`/theme to construct the view at all (its Paints resolve Material
 * theme color attributes in `init`), which is exactly what [Paparazzi]'s layoutlib-backed context
 * provides without needing a device -- the same reason [ScreenshotTest] uses it, just without
 * calling `snapshot()` here since this test asserts state, not pixels.
 */
class RotaryKnobViewTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "Theme.Laberampel")

    @Test
    fun valueClampsToTheZeroToOneRange() {
        val knob = RotaryKnobView(paparazzi.context)
        knob.value = 1.5f
        assertEquals(1f, knob.value, 1e-6f)

        knob.value = -0.5f
        assertEquals(0f, knob.value, 1e-6f)
    }

    @Test
    fun onValueChangedFiresWithTheClampedValueOnARealChange() {
        val knob = RotaryKnobView(paparazzi.context)
        var lastReported: Float? = null
        knob.onValueChanged = { lastReported = it }

        knob.value = 1.7f
        assertEquals(1f, lastReported)

        knob.value = 0.3f
        assertEquals(0.3f, lastReported)
    }

    @Test
    fun settingTheSameValueAgainDoesNotReFireTheCallback() {
        val knob = RotaryKnobView(paparazzi.context)
        knob.value = 0.4f
        var callbackCount = 0
        knob.onValueChanged = { callbackCount++ }

        knob.value = 0.4f // no real change
        assertEquals(0, callbackCount)

        knob.value = 0.6f // real change
        assertEquals(1, callbackCount)
    }

    @Test
    fun defaultValueIsZero() {
        val knob = RotaryKnobView(paparazzi.context)
        assertTrue(knob.value == 0f)
    }

    @Test
    fun accessibilityScrollActionsStepTheValue() {
        // View.performAccessibilityAction routes to the AccessibilityDelegate set in init() via
        // ViewCompat.setAccessibilityDelegate -- same path TalkBack's two-finger swipe would
        // trigger, exercised directly here rather than only implicitly via Espresso's
        // accessibility scanner (which checks for violations, not that scrolling actually moves
        // the value).
        val knob = RotaryKnobView(paparazzi.context)
        knob.value = 0.5f

        knob.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
        assertEquals(0.55f, knob.value, 1e-6f)

        knob.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        knob.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
        assertEquals(0.45f, knob.value, 1e-6f)
    }

    @Test
    fun accessibilityScrollActionsClampAtTheEdges() {
        val knob = RotaryKnobView(paparazzi.context)
        knob.value = 0.98f
        repeat(5) { knob.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null) }
        assertEquals(1f, knob.value, 1e-6f)

        knob.value = 0.02f
        repeat(5) { knob.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null) }
        assertEquals(0f, knob.value, 1e-6f)
    }
}
