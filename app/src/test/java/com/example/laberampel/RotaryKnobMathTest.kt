package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The knob's value semantics (DEVELOPMENT_PLAN.md §19) on the plain JVM: clamping, the
 * angle-to-value mapping with its dead zone, and the TalkBack step. The drawing is covered by
 * [ScreenshotLightTest]/[ScreenshotDarkTest]'s `settingsDialog` snapshots; the range semantics
 * on a device by the Compose UI suite. Until §46 this was `RotaryKnobViewTest`, which needed a
 * layoutlib context to construct the View at all.
 */
class RotaryKnobMathTest {

    @Test
    fun valueClampsToTheZeroToOneRange() {
        assertEquals(1f, RotaryKnobMath.clamp(1.5f), 1e-6f)
        assertEquals(0f, RotaryKnobMath.clamp(-0.5f), 1e-6f)
        assertEquals(0.3f, RotaryKnobMath.clamp(0.3f), 1e-6f)
    }

    @Test
    fun theSweepRunsFromSevenOClockToFiveOClock() {
        // Straight down-left of centre is the dial's zero, straight up its middle, down-right its full.
        assertEquals(0f, RotaryKnobMath.angleToValue(-1f, 1f), 1e-6f)
        assertEquals(0.5f, RotaryKnobMath.angleToValue(0f, -1f), 1e-6f)
        assertEquals(1f, RotaryKnobMath.angleToValue(1f, 1f), 1e-6f)
        // Due right of centre: (360 - 135) / 270 of the way round the sweep.
        assertEquals(225f / 270f, RotaryKnobMath.angleToValue(1f, 0f), 1e-6f)
    }

    @Test
    fun theDeadZoneSnapsToTheNearerEnd() {
        // Just past five o'clock (clockwise) snaps to full; just before seven o'clock to zero.
        assertEquals(1f, RotaryKnobMath.angleToValue(0.70f, 0.72f), 1e-6f)
        assertEquals(0f, RotaryKnobMath.angleToValue(-0.70f, 0.72f), 1e-6f)
    }

    @Test
    fun pointerAngleFollowsTheValue() {
        assertEquals(135f, RotaryKnobMath.pointerAngleDeg(0f), 1e-6f)
        assertEquals(270f, RotaryKnobMath.pointerAngleDeg(0.5f), 1e-6f)
        assertEquals(405f, RotaryKnobMath.pointerAngleDeg(1f), 1e-6f)
    }

    @Test
    fun accessibilityStepsMoveTheValueAndClampAtTheEdges() {
        assertEquals(0.55f, RotaryKnobMath.stepped(0.5f, forward = true), 1e-6f)
        assertEquals(0.45f, RotaryKnobMath.stepped(0.5f, forward = false), 1e-6f)
        var value = 0.98f
        repeat(5) { value = RotaryKnobMath.stepped(value, forward = true) }
        assertEquals(1f, value, 1e-6f)
        value = 0.02f
        repeat(5) { value = RotaryKnobMath.stepped(value, forward = false) }
        assertEquals(0f, value, 1e-6f)
    }
}
