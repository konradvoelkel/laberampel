package com.example.laberampel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.material.color.MaterialColors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import com.google.android.material.R as MaterialR

/**
 * An old-school rotary potentiometer dial for a single 0f..1f value (the owner's explicit ask,
 * DEVELOPMENT_PLAN.md: "look like a manual potentiometer knob dial" rather than a flat
 * [com.google.android.material.slider.Slider]). Sweeps 270 degrees, 7-o'clock to 5-o'clock, like
 * a physical knob rather than a full circle -- a full 360 degree dial has no visual "zero" or
 * "full" endpoint to anchor against.
 *
 * Touch mapping is absolute-angle-from-center, not drag-delta: touching anywhere on the dial
 * immediately maps to the value at that angle, same as turning a real knob by grabbing it
 * wherever your finger lands, and simpler/more predictable than relative-drag tracking.
 */
class RotaryKnobView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** Called on every value change, including mid-drag -- callers decide whether to treat that
     * as "live" (push immediately) or only commit on some other event. */
    var onValueChanged: ((Float) -> Unit)? = null

    var value: Float = 0f
        set(newValue) {
            val clamped = newValue.coerceIn(0f, 1f)
            if (field == clamped) return
            field = clamped
            updateAccessibilityValue()
            invalidate()
            onValueChanged?.invoke(clamped)
        }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = MaterialColors.getColor(this@RotaryKnobView, MaterialR.attr.colorSurfaceVariant, 0)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = MaterialColors.getColor(this@RotaryKnobView, MaterialR.attr.colorPrimary, 0)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = MaterialColors.getColor(this@RotaryKnobView, MaterialR.attr.colorOutline, 0)
    }
    private val knobBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = MaterialColors.getColor(this@RotaryKnobView, MaterialR.attr.colorSurface, 0)
    }
    private val pointerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = MaterialColors.getColor(this@RotaryKnobView, MaterialR.attr.colorPrimary, 0)
    }

    private val arcBounds = RectF()

    init {
        isFocusable = true
        isClickable = true
        ViewCompat.setAccessibilityDelegate(this, AccessibilityDelegate())
        updateAccessibilityValue()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (DESIRED_SIZE_DP * resources.displayMetrics.density).toInt()
        val width = resolveSize(desired, widthMeasureSpec)
        val height = resolveSize(desired, heightMeasureSpec)
        val size = min(width, height)
        setMeasuredDimension(size, size)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val strokeWidth = w * TRACK_STROKE_FRACTION
        trackPaint.strokeWidth = strokeWidth
        progressPaint.strokeWidth = strokeWidth
        val inset = strokeWidth / 2f + w * 0.04f
        arcBounds.set(inset, inset, w - inset, h - inset)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawArc(arcBounds, START_ANGLE_DEG, SWEEP_ANGLE_DEG, false, trackPaint)
        if (value > 0f) {
            canvas.drawArc(arcBounds, START_ANGLE_DEG, SWEEP_ANGLE_DEG * value, false, progressPaint)
        }

        val centerX = width / 2f
        val centerY = height / 2f
        val ringRadius = arcBounds.width() / 2f
        val knobRadius = ringRadius * KNOB_BODY_FRACTION

        // Tick marks at 0%, 10%, ..., 100%.
        tickPaint.strokeWidth = width * 0.01f
        for (i in 0..TICK_COUNT) {
            val angleDeg = START_ANGLE_DEG + SWEEP_ANGLE_DEG * i / TICK_COUNT
            val angleRad = Math.toRadians(angleDeg.toDouble())
            val outer = ringRadius + trackPaint.strokeWidth / 2f + width * 0.02f
            val innerR = outer - width * 0.03f
            canvas.drawLine(
                (centerX + innerR * cos(angleRad)).toFloat(),
                (centerY + innerR * sin(angleRad)).toFloat(),
                (centerX + outer * cos(angleRad)).toFloat(),
                (centerY + outer * sin(angleRad)).toFloat(),
                tickPaint,
            )
        }

        canvas.drawCircle(centerX, centerY, knobRadius, knobBodyPaint)

        val pointerAngleRad = Math.toRadians((START_ANGLE_DEG + SWEEP_ANGLE_DEG * value).toDouble())
        pointerPaint.strokeWidth = width * 0.025f
        canvas.drawLine(
            centerX,
            centerY,
            (centerX + knobRadius * 0.85f * cos(pointerAngleRad)).toFloat(),
            (centerY + knobRadius * 0.85f * sin(pointerAngleRad)).toFloat(),
            pointerPaint,
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                value = angleToValue(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** Maps an absolute touch point to a 0f..1f value by the angle from the view's center,
     * clamping to the nearer end if the touch falls in the dial's bottom "dead zone" (the 90
     * degrees not covered by the 270-degree sweep) rather than jumping unpredictably. */
    private fun angleToValue(x: Float, y: Float): Float {
        val dx = x - width / 2f
        val dy = y - height / 2f
        var angleDeg = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        // Normalize into [START_ANGLE_DEG, START_ANGLE_DEG + 360).
        while (angleDeg < START_ANGLE_DEG) angleDeg += 360f
        while (angleDeg >= START_ANGLE_DEG + 360f) angleDeg -= 360f

        val offset = angleDeg - START_ANGLE_DEG
        if (offset > SWEEP_ANGLE_DEG) {
            // In the dead zone: snap to whichever end is angularly closer.
            val distanceToMax = offset - SWEEP_ANGLE_DEG
            val distanceToMin = 360f - offset
            return if (distanceToMin < distanceToMax) 0f else 1f
        }
        return (offset / SWEEP_ANGLE_DEG).coerceIn(0f, 1f)
    }

    private fun updateAccessibilityValue() {
        contentDescription = context.getString(R.string.rotary_knob_value_description, (value * 100).toInt())
    }

    private inner class AccessibilityDelegate : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.SeekBar"
            info.rangeInfo = AccessibilityNodeInfoCompat.RangeInfoCompat.obtain(
                AccessibilityNodeInfoCompat.RangeInfoCompat.RANGE_TYPE_PERCENT,
                0f,
                100f,
                value * 100f,
            )
            info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
        }

        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                    value += ACCESSIBILITY_STEP
                    return true
                }
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    value -= ACCESSIBILITY_STEP
                    return true
                }
            }
            return super.performAccessibilityAction(host, action, args)
        }
    }

    companion object {
        private const val START_ANGLE_DEG = 135f
        private const val SWEEP_ANGLE_DEG = 270f
        private const val DESIRED_SIZE_DP = 140
        private const val TRACK_STROKE_FRACTION = 0.06f
        private const val KNOB_BODY_FRACTION = 0.55f
        private const val TICK_COUNT = 10
        private const val ACCESSIBILITY_STEP = 0.05f
    }
}
