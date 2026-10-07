package com.example.laberampel

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/**
 * The in-house colour picker (DEVELOPMENT_PLAN.md §34.7, decision 18): a dialog of twelve fixed
 * swatches, the same twelve [PALETTE] the speaker slots cycle through, so nothing in the app can
 * end up in a colour that is not one of them. Replaces the 2021 JitPack `ColorPicker` library --
 * one fewer dependency that could add a permission through manifest merging (§31.4), and code
 * this project controls. Compose since §46; the palette, the slot mapping and the ink rule below
 * are the parts `tools/speaker_palette.py --check` reads, and they did not move.
 *
 * Each swatch is a 48 dp circle with a named content description (`speaker_color_names`), the
 * current colour outlined; tapping one picks it and closes the dialog.
 */
object SpeakerColorPicker {

    /** Colour resources by slot order: Okabe-Ito first, then the brand family (§34.7, §38.3). */
    val PALETTE = intArrayOf(
        R.color.speaker_1,
        R.color.speaker_2,
        R.color.speaker_3,
        R.color.speaker_4,
        R.color.speaker_5,
        R.color.speaker_6,
        R.color.speaker_7,
        R.color.speaker_8,
        R.color.speaker_9,
        R.color.speaker_10,
        R.color.speaker_11,
        R.color.speaker_12,
    )

    fun colorForSlot(context: Context, slot: Int): Int =
        ContextCompat.getColor(context, PALETTE[slot % PALETTE.size])

    /**
     * The relative luminance at which black and white ink are equally legible: WCAG 2.1 contrast
     * is (L1+0.05)/(L2+0.05), so white gives 1.05/(Y+0.05) and black gives (Y+0.05)/0.05, and the
     * two are equal at Y = sqrt(1.05 * 0.05) - 0.05. Above it black wins, below it white does --
     * there is no judgment left in this number, which is why it is computed and not chosen.
     * It was 0.35 until 2026-09-24; that put a 2.85:1 check mark on the grey swatch, under the
     * 3:1 WCAG 1.4.11 asks of a graphical object (DEVELOPMENT_PLAN.md 38.3, 38.7).
     */
    const val INK_CROSSOVER_LUMINANCE = 0.17912878474779202  // sqrt(1.05 * 0.05) - 0.05

    /** Black or white, whichever reads on [color] -- for the check mark on the chosen swatch. */
    fun contrastingInk(color: Int): Int {
        val r = (color shr 16 and 0xFF) / 255.0
        val g = (color shr 8 and 0xFF) / 255.0
        val b = (color and 0xFF) / 255.0
        fun lin(c: Double) = if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        val luminance = 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
        return if (luminance > INK_CROSSOVER_LUMINANCE) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }

    const val COLUMNS = 4
    val SWATCH_SIZE = 48.dp
}

/** The picker's content on its own, so a screenshot test can render it without a window. */
@Composable
fun SpeakerColorGrid(
    selectedColor: Int?,
    onPicked: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val names = stringArrayResource(R.array.speaker_color_names)
    val outline = MaterialTheme.colorScheme.onSurface
    val palette = SpeakerColorPicker.PALETTE
    Column(modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        palette.indices.chunked(SpeakerColorPicker.COLUMNS).forEach { rowIndices ->
            Row(Modifier.fillMaxWidth()) {
                rowIndices.forEach { index ->
                    val color = colorResource(palette[index]).toArgbInt()
                    val selected = selectedColor != null && (selectedColor or 0xFF000000.toInt()) == color
                    val name = names.getOrElse(index) { "#%06X".format(color and 0xFFFFFF) }
                    // Fixed square cells, centred in equal-width columns: a weight on the swatch
                    // itself would stretch the circle into an ellipse.
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .padding(6.dp)
                                .size(SpeakerColorPicker.SWATCH_SIZE)
                                .clip(CircleShape)
                                .background(Color(color))
                                .then(if (selected) Modifier.border(3.dp, outline, CircleShape) else Modifier)
                                .semantics {
                                    contentDescription = name
                                    this.selected = selected
                                }
                                .clickable(role = Role.Button) { onPicked(color) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_check_24),
                                    contentDescription = null,
                                    tint = Color(SpeakerColorPicker.contrastingInk(color)),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The dialog around [SpeakerColorGrid]: a title naming the speaker, the grid, Cancel. */
@Composable
fun SpeakerColorPickerDialog(
    title: String,
    selectedColor: Int?,
    onDismiss: () -> Unit,
    onPicked: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            SpeakerColorGrid(selectedColor = selectedColor, onPicked = { color ->
                onPicked(color)
                onDismiss()
            })
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
        },
    )
}

/** The ARGB int of a Compose colour, the form the rest of the app keeps speaker colours in. */
fun Color.toArgbInt(): Int = toArgb()
