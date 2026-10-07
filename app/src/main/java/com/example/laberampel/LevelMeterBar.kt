package com.example.laberampel

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The meter's horizontal scale in dBFS, shared with the "This is too loud" line's range. */
object LevelMeterScale {
    const val MIN_DB = -60f
    const val MAX_DB = 0f
}

/**
 * The level-only mode's big meter (DEVELOPMENT_PLAN.md §34.5): a wide horizontal bar from
 * [LevelMeterScale.MIN_DB] to [LevelMeterScale.MAX_DB], the "too loud" line as a marker, and the
 * three bands behind it -- green below line − 6 dB, amber up to the line, red above -- in the
 * classic Lärmampel colours that §34.1 decision 16 allows in this one mode. The filled part takes
 * the colour of the band the level is in, so the state reads from across a classroom without any
 * text.
 *
 * [levelDb] is a lambda, read inside the draw pass: the level arrives many times a second and a
 * new value then redraws this canvas without recomposing anything (§46.4).
 */
@Composable
fun LevelMeterBar(
    levelDb: () -> Float,
    lineDb: Float,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colorBelow = colorResource(R.color.level_below)
    val colorNear = colorResource(R.color.level_near)
    val colorAbove = colorResource(R.color.level_above)
    val lineColor = MaterialTheme.colorScheme.onSurface
    Canvas(
        modifier
            .fillMaxWidth()
            .height(72.dp)
            .clipToBounds()
            .semantics { this.contentDescription = contentDescription },
    ) {
        val top = 0f
        val bottom = size.height
        val left = 0f
        val right = size.width
        val radius = (bottom - top) * 0.25f
        val bandAlpha = 0x40 / 255f

        fun xFor(db: Float): Float {
            val t = ((db - LevelMeterScale.MIN_DB) / (LevelMeterScale.MAX_DB - LevelMeterScale.MIN_DB)).coerceIn(0f, 1f)
            return left + t * (right - left)
        }

        // Faint bands, so the colour of the bar's own fill is what carries the state.
        val nearStart = xFor(lineDb - LevelMeter.BAND_WIDTH_DB)
        val lineX = xFor(lineDb)
        drawRoundRect(colorBelow.copy(alpha = bandAlpha), Offset(left, top), Size(nearStart - left, bottom - top), CornerRadius(radius))
        drawRect(colorNear.copy(alpha = bandAlpha), Offset(nearStart, top), Size(lineX - nearStart, bottom - top))
        drawRoundRect(colorAbove.copy(alpha = bandAlpha), Offset(lineX, top), Size(right - lineX, bottom - top), CornerRadius(radius))

        val level = levelDb()
        val fill = when (LevelMeter.bandFor(level, lineDb)) {
            LevelMeter.Band.BELOW -> colorBelow
            LevelMeter.Band.NEAR -> colorNear
            LevelMeter.Band.ABOVE -> colorAbove
        }
        val inset = (bottom - top) * 0.2f
        val fillWidth = xFor(level) - left
        if (fillWidth > 0f) {
            drawRoundRect(fill, Offset(left, top + inset), Size(fillWidth, bottom - top - 2 * inset), CornerRadius(radius * 0.6f))
        }

        drawLine(lineColor, Offset(lineX, top - inset * 0.5f), Offset(lineX, bottom + inset * 0.5f), strokeWidth = 3.dp.toPx())
    }
}
