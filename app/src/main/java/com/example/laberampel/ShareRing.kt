package com.example.laberampel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One arc of the ring. [fraction] over all visible slices should sum to about 1; [color] is an
 * ARGB int, the form the rest of the app keeps speaker colours in. */
data class RingSlice(
    val slot: Int,
    val fraction: Float,
    val color: Int,
    val turns: Int,
    val isCurrent: Boolean,
)

/**
 * The table view's ring (DEVELOPMENT_PLAN.md §34.7): one arc per slot, its length proportional
 * to that slot's share of the speech so far, in the slot's colour; small ticks across the arc,
 * one per turn; the current speaker's arc a little thicker. No text inside the ring on purpose --
 * a phone lying flat between people is read from every side, and any text is upside down for
 * half of them. The names live in a legend the screen draws below.
 *
 * Accessibility: the whole ring is one node whose [contentDescription] lists every slice ("Anna,
 * 40 %, 12 turns; …"), built by the caller from the names it knows.
 */
@Composable
fun ShareRing(
    slices: List<RingSlice>,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 260.dp,
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val tickColor = MaterialTheme.colorScheme.surface
    Canvas(
        modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription },
    ) {
        val s = min(this.size.width, this.size.height)
        if (s <= 0f) return@Canvas
        val stroke = s * STROKE_FRACTION
        val currentStroke = stroke * CURRENT_STROKE_SCALE
        val inset = currentStroke / 2f + s * 0.02f
        val topLeft = Offset(inset, inset)
        val arcSize = Size(s - 2 * inset, s - 2 * inset)
        val radius = arcSize.width / 2f
        val cx = inset + radius
        val cy = inset + radius

        drawArc(trackColor, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))

        val total = slices.sumOf { it.fraction.toDouble() }.toFloat()
        if (total <= 0f) return@Canvas
        val gapDeg = if (slices.size > 1) GAP_DEG else 0f
        val available = 360f - gapDeg * slices.size
        var angle = START_ANGLE_DEG
        for (slice in slices) {
            val sweep = available * (slice.fraction / total)
            if (sweep <= 0f) continue
            val arcStroke = if (slice.isCurrent) currentStroke else stroke
            drawArc(Color(slice.color), angle, sweep, false, topLeft, arcSize, style = Stroke(arcStroke, cap = StrokeCap.Butt))

            // Turn ticks: notches across the arc in the surface colour, evenly spaced, capped so
            // a very talkative slice does not dissolve into a dashed line.
            val ticks = min(slice.turns, (sweep / MIN_TICK_SPACING_DEG).toInt())
            if (ticks > 0) {
                val half = arcStroke / 2f
                val innerR = radius - half * TICK_DEPTH
                val outerR = radius + half * TICK_DEPTH
                for (i in 1..ticks) {
                    val a = Math.toRadians((angle + sweep * i / (ticks + 1)).toDouble())
                    drawLine(
                        tickColor,
                        Offset((cx + innerR * cos(a)).toFloat(), (cy + innerR * sin(a)).toFloat()),
                        Offset((cx + outerR * cos(a)).toFloat(), (cy + outerR * sin(a)).toFloat()),
                        strokeWidth = s * TICK_WIDTH_FRACTION,
                    )
                }
            }
            angle += sweep + gapDeg
        }
    }
}

private const val STROKE_FRACTION = 0.13f
private const val CURRENT_STROKE_SCALE = 1.3f
private const val START_ANGLE_DEG = -90f
private const val GAP_DEG = 2.5f
private const val MIN_TICK_SPACING_DEG = 3f
private const val TICK_WIDTH_FRACTION = 0.006f
private const val TICK_DEPTH = 0.55f
