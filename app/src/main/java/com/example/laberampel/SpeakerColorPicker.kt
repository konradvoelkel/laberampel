package com.example.laberampel

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * The in-house colour picker (DEVELOPMENT_PLAN.md §34.7, decision 18): a dialog of twelve fixed
 * swatches, the same twelve [PALETTE] the speaker slots cycle through, so nothing in the app can
 * end up in a colour that is not one of them. Replaces the 2021 JitPack `ColorPicker` library --
 * one fewer dependency that could add a permission through manifest merging (§31.4), and code
 * this project controls.
 *
 * Each swatch is a 48 dp circle with a named content description (`speaker_color_names`), the
 * current colour outlined; tapping one picks it and closes the dialog.
 */
object SpeakerColorPicker {

    /** Colour resources by slot order: Okabe-Ito first, then the brand indigo family (§34.7). */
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

    fun show(context: Context, title: CharSequence, selectedColor: Int?, onPicked: (Int) -> Unit) {
        var dialog: android.app.Dialog? = null
        val grid = buildGrid(context, selectedColor) { color ->
            onPicked(color)
            dialog?.dismiss()
        }
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(grid)
            .setNegativeButton(R.string.settings_cancel, null)
            .show()
    }

    /** The dialog's content on its own, so a screenshot test can render it without a window. */
    fun buildGrid(context: Context, selectedColor: Int?, onPicked: (Int) -> Unit): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()
        val names = context.resources.getStringArray(R.array.speaker_color_names)
        val outline = MaterialColors.getColor(context, MaterialR.attr.colorOnSurface, 0)
        return GridLayout(context).apply {
            columnCount = COLUMNS
            setPadding(dp(16), dp(8), dp(16), dp(8))
            PALETTE.forEachIndexed { index, res ->
                val color = ContextCompat.getColor(context, res)
                val selected = selectedColor != null && (selectedColor or 0xFF000000.toInt()) == color
                val swatch = AppCompatImageView(context).apply {
                    val size = dp(SWATCH_DP)
                    // Fixed square cells, centred in equal-width columns: a weight on the cell
                    // itself would stretch the circle into an ellipse.
                    layoutParams = GridLayout.LayoutParams(
                        GridLayout.spec(GridLayout.UNDEFINED),
                        GridLayout.spec(GridLayout.UNDEFINED, GridLayout.CENTER, 1f),
                    ).apply {
                        width = size
                        height = size
                        setMargins(dp(6), dp(6), dp(6), dp(6))
                    }
                    scaleType = ImageView.ScaleType.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                        if (selected) setStroke(dp(3), outline)
                    }
                    if (selected) {
                        setImageResource(R.drawable.ic_check_24)
                        imageTintList = ColorStateList.valueOf(contrastingInk(color))
                    }
                    contentDescription = names.getOrElse(index) { "#%06X".format(color and 0xFFFFFF) }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onPicked(color) }
                }
                addView(swatch)
            }
        }
    }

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

    private const val COLUMNS = 4
    private const val SWATCH_DP = 48
}
