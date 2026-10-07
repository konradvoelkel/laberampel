package com.example.laberampel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * The pure half of the rotary knob: angles, clamping and the TalkBack step, with no Compose and
 * no Android in it, so [RotaryKnobMathTest] runs on the plain JVM. The constants are the ones
 * `RotaryKnobView` carried until DEVELOPMENT_PLAN.md §46: a 270-degree sweep from 7 o'clock to
 * 5 o'clock, like a physical potentiometer rather than a full circle, which has no visual "zero"
 * or "full" endpoint to anchor against.
 */
object RotaryKnobMath {
    const val START_ANGLE_DEG = 135f
    const val SWEEP_ANGLE_DEG = 270f
    const val ACCESSIBILITY_STEP = 0.05f
    const val TICK_COUNT = 10

    fun clamp(value: Float): Float = value.coerceIn(0f, 1f)

    /**
     * Maps a touch point, given as its offset from the dial's centre, to a 0f..1f value by its
     * absolute angle -- touching anywhere on the dial jumps to the value at that angle, same as
     * grabbing a real knob wherever your finger lands. A touch in the bottom "dead zone" (the 90
     * degrees the sweep does not cover) snaps to whichever end is angularly closer rather than
     * jumping unpredictably.
     */
    fun angleToValue(dx: Float, dy: Float): Float {
        var angleDeg = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        while (angleDeg < START_ANGLE_DEG) angleDeg += 360f
        while (angleDeg >= START_ANGLE_DEG + 360f) angleDeg -= 360f
        val offset = angleDeg - START_ANGLE_DEG
        if (offset > SWEEP_ANGLE_DEG) {
            val distanceToMax = offset - SWEEP_ANGLE_DEG
            val distanceToMin = 360f - offset
            return if (distanceToMin < distanceToMax) 0f else 1f
        }
        return clamp(offset / SWEEP_ANGLE_DEG)
    }

    /** Where the pointer line points for [value], in degrees, screen convention (clockwise). */
    fun pointerAngleDeg(value: Float): Float = START_ANGLE_DEG + SWEEP_ANGLE_DEG * clamp(value)

    /** One TalkBack step up or down, clamped: the old `ACTION_SCROLL_FORWARD/BACKWARD` semantics. */
    fun stepped(value: Float, forward: Boolean): Float =
        clamp(clamp(value) + if (forward) ACCESSIBILITY_STEP else -ACCESSIBILITY_STEP)
}

/**
 * An old-school rotary potentiometer dial for a single 0f..1f value (the owner's explicit ask,
 * DEVELOPMENT_PLAN.md §19: "look like a manual potentiometer knob dial", not a flat slider).
 *
 * [onValueChange] fires on every change including mid-drag, and only on a real change of the
 * clamped value -- the caller decides whether to treat that as live or to commit later. The
 * gesture consumes its pointer events from the first down, so a knob inside a scrolling dialog
 * body (§41.2) keeps its drag instead of scrolling the dialog. TalkBack sees a SeekBar-like range
 * at 0..100 % and adjusts it through `setProgress`.
 */
@Composable
fun RotaryKnob(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 140.dp,
) {
    val clamped = RotaryKnobMath.clamp(value)
    val description = stringResource(R.string.rotary_knob_value_description, (clamped * 100).toInt())
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val progressColor = MaterialTheme.colorScheme.primary
    val tickColor = MaterialTheme.colorScheme.outline
    val bodyColor = MaterialTheme.colorScheme.surface
    val currentValue by rememberUpdatedState(clamped)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val propose: (Float) -> Unit = { raw ->
        val next = RotaryKnobMath.clamp(raw)
        if (next != currentValue) currentOnValueChange(next)
    }

    Canvas(
        modifier
            .size(size)
            .testTag(TestTags.SETTINGS_KNOB)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(clamped * 100f, 0f..100f)
                if (enabled) {
                    setProgress { target ->
                        propose(target / 100f)
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val centerX = this.size.width / 2f
                    val centerY = this.size.height / 2f
                    propose(RotaryKnobMath.angleToValue(down.position.x - centerX, down.position.y - centerY))
                    drag(down.id) { change ->
                        propose(RotaryKnobMath.angleToValue(change.position.x - centerX, change.position.y - centerY))
                        change.consume()
                    }
                }
            },
    ) {
        val w = this.size.width
        val h = this.size.height
        val strokeWidth = w * TRACK_STROKE_FRACTION
        val inset = strokeWidth / 2f + w * 0.04f
        val arcTopLeft = Offset(inset, inset)
        val arcSize = Size(w - 2 * inset, h - 2 * inset)
        val roundStroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)

        drawArc(trackColor, RotaryKnobMath.START_ANGLE_DEG, RotaryKnobMath.SWEEP_ANGLE_DEG, false, arcTopLeft, arcSize, style = roundStroke)
        if (clamped > 0f) {
            drawArc(progressColor, RotaryKnobMath.START_ANGLE_DEG, RotaryKnobMath.SWEEP_ANGLE_DEG * clamped, false, arcTopLeft, arcSize, style = roundStroke)
        }

        val centerX = w / 2f
        val centerY = h / 2f
        val ringRadius = arcSize.width / 2f
        val knobRadius = ringRadius * KNOB_BODY_FRACTION

        // Tick marks at 0%, 10%, ..., 100%.
        val tickStroke = w * 0.01f
        for (i in 0..RotaryKnobMath.TICK_COUNT) {
            val angleDeg = RotaryKnobMath.START_ANGLE_DEG + RotaryKnobMath.SWEEP_ANGLE_DEG * i / RotaryKnobMath.TICK_COUNT
            val angleRad = Math.toRadians(angleDeg.toDouble())
            val outer = ringRadius + strokeWidth / 2f + w * 0.02f
            val innerR = outer - w * 0.03f
            drawLine(
                tickColor,
                Offset((centerX + innerR * cos(angleRad)).toFloat(), (centerY + innerR * sin(angleRad)).toFloat()),
                Offset((centerX + outer * cos(angleRad)).toFloat(), (centerY + outer * sin(angleRad)).toFloat()),
                strokeWidth = tickStroke,
            )
        }

        drawCircle(bodyColor, knobRadius, Offset(centerX, centerY))

        val pointerAngleRad = Math.toRadians(RotaryKnobMath.pointerAngleDeg(clamped).toDouble())
        drawLine(
            progressColor,
            Offset(centerX, centerY),
            Offset(
                (centerX + knobRadius * 0.85f * cos(pointerAngleRad)).toFloat(),
                (centerY + knobRadius * 0.85f * sin(pointerAngleRad)).toFloat(),
            ),
            strokeWidth = w * 0.025f,
            cap = StrokeCap.Round,
        )
    }
}

private const val TRACK_STROKE_FRACTION = 0.06f
private const val KNOB_BODY_FRACTION = 0.55f
