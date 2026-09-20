package com.example.laberampel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * The level-only mode's big meter (DEVELOPMENT_PLAN.md §34.5): a wide horizontal bar from
 * [MIN_DB] to [MAX_DB], the "too loud" line as a marker, and the three bands behind it -- green
 * below line − 6 dB, amber up to the line, red above -- in the classic Lärmampel colours that
 * §34.1 decision 16 allows in this one mode. The filled part takes the colour of the band the
 * level is in, so the state reads from across a classroom without any text.
 *
 * The description for TalkBack is set by the Activity ("Room level: too loud").
 */
class LevelMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var levelDb: Float = LoudnessMeter.SILENCE_DBFS
        set(value) {
            field = value
            invalidate()
        }

    var lineDb: Float = AppSettings.DEFAULT_TOO_LOUD_LINE_DB
        set(value) {
            field = value
            invalidate()
        }

    private val colorBelow = ContextCompat.getColor(context, R.color.level_below)
    private val colorNear = ContextCompat.getColor(context, R.color.level_near)
    private val colorAbove = ContextCompat.getColor(context, R.color.level_above)

    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = MaterialColors.getColor(this@LevelMeterView, MaterialR.attr.colorOnSurface, 0)
    }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val width = resolveSize((DESIRED_WIDTH_DP * density).roundToInt(), widthMeasureSpec)
        val height = resolveSize((DESIRED_HEIGHT_DP * density).roundToInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    private fun xFor(db: Float): Float {
        val t = ((db - MIN_DB) / (MAX_DB - MIN_DB)).coerceIn(0f, 1f)
        return paddingLeft + t * (width - paddingLeft - paddingRight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val top = paddingTop.toFloat()
        val bottom = (height - paddingBottom).toFloat()
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val radius = (bottom - top) * 0.25f
        val bandAlpha = 0x40

        // Faint bands, so the colour of the bar's own fill is what carries the state.
        val nearStart = xFor(lineDb - LevelMeter.BAND_WIDTH_DB)
        val lineX = xFor(lineDb)
        bandPaint.color = (colorBelow and 0xFFFFFF) or (bandAlpha shl 24)
        rect.set(left, top, nearStart, bottom)
        canvas.drawRoundRect(rect, radius, radius, bandPaint)
        bandPaint.color = (colorNear and 0xFFFFFF) or (bandAlpha shl 24)
        rect.set(nearStart, top, lineX, bottom)
        canvas.drawRect(rect, bandPaint)
        bandPaint.color = (colorAbove and 0xFFFFFF) or (bandAlpha shl 24)
        rect.set(lineX, top, right, bottom)
        canvas.drawRoundRect(rect, radius, radius, bandPaint)

        fillPaint.color = when (LevelMeter.bandFor(levelDb, lineDb)) {
            LevelMeter.Band.BELOW -> colorBelow
            LevelMeter.Band.NEAR -> colorNear
            LevelMeter.Band.ABOVE -> colorAbove
        }
        val inset = (bottom - top) * 0.2f
        rect.set(left, top + inset, xFor(levelDb), bottom - inset)
        if (rect.width() > 0f) canvas.drawRoundRect(rect, radius * 0.6f, radius * 0.6f, fillPaint)

        linePaint.strokeWidth = resources.displayMetrics.density * 3f
        canvas.drawLine(lineX, top - inset * 0.5f, lineX, bottom + inset * 0.5f, linePaint)
    }

    companion object {
        const val MIN_DB = -60f
        const val MAX_DB = 0f
        private const val DESIRED_WIDTH_DP = 320
        private const val DESIRED_HEIGHT_DP = 72
    }
}
