package com.example.laberampel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import com.google.android.material.R as MaterialR

/**
 * The table view's ring (DEVELOPMENT_PLAN.md §34.7): one arc per slot, its length proportional
 * to that slot's share of the speech so far, in the slot's colour; small ticks across the arc,
 * one per turn; the current speaker's arc a little thicker. No text inside the ring on purpose --
 * a phone lying flat between people is read from every side, and any text is upside down for
 * half of them. The names live in a legend the Activity draws below.
 *
 * Accessibility: the whole ring is one node whose description lists every slice ("Anna, 40 %,
 * 12 turns; …"), built by the Activity from the names it knows and set through [contentDescription].
 */
class ShareRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** One arc. [fraction] over all visible slices should sum to about 1. */
    data class Slice(
        val slot: Int,
        val fraction: Float,
        val color: Int,
        val turns: Int,
        val isCurrent: Boolean,
    )

    private var slices: List<Slice> = emptyList()

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = MaterialColors.getColor(this@ShareRingView, MaterialR.attr.colorSurfaceVariant, 0)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
        color = MaterialColors.getColor(this@ShareRingView, MaterialR.attr.colorSurface, 0)
    }
    private val bounds = RectF()

    fun setSlices(newSlices: List<Slice>) {
        slices = newSlices
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (DESIRED_SIZE_DP * resources.displayMetrics.density).roundToInt()
        val width = resolveSize(desired, widthMeasureSpec)
        val height = resolveSize(desired, heightMeasureSpec)
        val size = min(width, height)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val stroke = size * STROKE_FRACTION
        val currentStroke = stroke * CURRENT_STROKE_SCALE
        val inset = currentStroke / 2f + size * 0.02f
        bounds.set(inset, inset, size - inset, size - inset)
        val radius = bounds.width() / 2f
        val cx = bounds.centerX()
        val cy = bounds.centerY()

        trackPaint.strokeWidth = stroke
        canvas.drawArc(bounds, 0f, 360f, false, trackPaint)

        val total = slices.sumOf { it.fraction.toDouble() }.toFloat()
        if (total <= 0f) return
        val gapDeg = if (slices.size > 1) GAP_DEG else 0f
        val available = 360f - gapDeg * slices.size
        var angle = START_ANGLE_DEG
        for (slice in slices) {
            val sweep = available * (slice.fraction / total)
            if (sweep <= 0f) continue
            arcPaint.color = slice.color
            arcPaint.strokeWidth = if (slice.isCurrent) currentStroke else stroke
            canvas.drawArc(bounds, angle, sweep, false, arcPaint)

            // Turn ticks: notches across the arc in the surface colour, evenly spaced, capped so
            // a very talkative slice does not dissolve into a dashed line.
            val ticks = min(slice.turns, (sweep / MIN_TICK_SPACING_DEG).toInt())
            if (ticks > 0) {
                tickPaint.strokeWidth = size * TICK_WIDTH_FRACTION
                val half = arcPaint.strokeWidth / 2f
                val innerR = radius - half * TICK_DEPTH
                val outerR = radius + half * TICK_DEPTH
                for (i in 1..ticks) {
                    val a = Math.toRadians((angle + sweep * i / (ticks + 1)).toDouble())
                    canvas.drawLine(
                        (cx + innerR * cos(a)).toFloat(),
                        (cy + innerR * sin(a)).toFloat(),
                        (cx + outerR * cos(a)).toFloat(),
                        (cy + outerR * sin(a)).toFloat(),
                        tickPaint,
                    )
                }
            }
            angle += sweep + gapDeg
        }
    }

    companion object {
        private const val DESIRED_SIZE_DP = 260
        private const val STROKE_FRACTION = 0.13f
        private const val CURRENT_STROKE_SCALE = 1.3f
        private const val START_ANGLE_DEG = -90f
        private const val GAP_DEG = 2.5f
        private const val MIN_TICK_SPACING_DEG = 3f
        private const val TICK_WIDTH_FRACTION = 0.006f
        private const val TICK_DEPTH = 0.55f
    }
}
