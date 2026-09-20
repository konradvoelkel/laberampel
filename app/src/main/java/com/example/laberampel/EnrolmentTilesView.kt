package com.example.laberampel

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * The "say your name" tiles on the setup screen (DEVELOPMENT_PLAN.md §34.4): one row per expected
 * speaker, following the count chips, each with the colour that slot will have, a name field, a
 * microphone button that becomes a check mark once a voice is recorded, and a clear button.
 * The state itself lives in [EnrolmentSession] (RAM only); this view only shows and edits it and
 * asks the Activity to record through [onRecord], since recording needs the permission flow.
 */
class EnrolmentTilesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    var onRecord: ((tile: Int) -> Unit)? = null
    var onCleared: ((tile: Int) -> Unit)? = null

    private var tileCount = 0
    private var recordingTile: Int? = null
    private var tilesEnabled = true

    init {
        orientation = VERTICAL
    }

    /** Rebuilds the rows for [count] tiles. State for tiles beyond the count stays in
     * [EnrolmentSession] untouched, so lowering and raising the count does not lose a recording. */
    fun setTileCount(count: Int) {
        if (count == tileCount && childCount == count) {
            refreshAll()
            return
        }
        tileCount = count
        removeAllViews()
        for (tile in 0 until count) addView(buildTile(tile))
        refreshAll()
    }

    fun setTilesEnabled(enabled: Boolean) {
        tilesEnabled = enabled
        refreshAll()
    }

    /** Marks one tile as recording (or none), with a live status line. */
    fun setRecording(tile: Int?, speechMs: Long = 0L) {
        recordingTile = tile
        refreshAll()
        if (tile != null) {
            statusView(tile)?.apply {
                visibility = View.VISIBLE
                text = context.getString(R.string.enrolment_recording) +
                    "  " + "%.1f s".format(speechMs / 1000f)
            }
        }
    }

    /** Shows a one-line result on a tile: [R.string.enrolment_done] or a failure message. */
    fun showStatus(tile: Int, message: CharSequence?) {
        statusView(tile)?.apply {
            visibility = if (message == null) View.GONE else View.VISIBLE
            text = message
        }
    }

    fun refreshAll() {
        for (tile in 0 until childCount) refresh(tile)
    }

    private fun statusView(tile: Int): TextView? = getChildAt(tile)?.findViewById(R.id.enrolmentTileStatus)

    private fun displayName(tile: Int): String =
        EnrolmentSession.names[tile]?.trim()?.ifEmpty { null }
            ?: context.getString(R.string.speaker_row_format, tile + 1)

    private fun refresh(tile: Int) {
        val row = getChildAt(tile) ?: return
        val enrolled = EnrolmentSession.seeds.containsKey(tile)
        val recording = recordingTile == tile
        val name = displayName(tile)
        val record = row.findViewById<MaterialButton>(R.id.enrolmentTileRecord)
        record.setIconResource(if (enrolled && !recording) R.drawable.ic_check_24 else R.drawable.ic_mic_24)
        record.contentDescription = context.getString(
            if (enrolled) R.string.enrolment_redo_description else R.string.enrolment_record_description,
            name,
        )
        record.isEnabled = tilesEnabled && recordingTile == null
        record.iconTint = ColorStateList.valueOf(
            MaterialColors.getColor(record, if (enrolled) MaterialR.attr.colorPrimary else MaterialR.attr.colorOnSurfaceVariant),
        )
        val clear = row.findViewById<MaterialButton>(R.id.enrolmentTileClear)
        val hasSomething = enrolled || !EnrolmentSession.names[tile].isNullOrBlank()
        clear.visibility = if (hasSomething) View.VISIBLE else View.INVISIBLE
        clear.isEnabled = tilesEnabled && recordingTile == null
        clear.contentDescription = context.getString(R.string.enrolment_clear_description, name)
        row.findViewById<AppCompatEditText>(R.id.enrolmentTileName).isEnabled = tilesEnabled
        if (!recording) {
            val status = statusView(tile)
            if (status != null && status.text == context.getString(R.string.enrolment_recording)) status.visibility = View.GONE
        }
    }

    private fun buildTile(tile: Int): View {
        fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
        val row = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
        }
        val line = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        val swatch = View(context).apply {
            id = R.id.enrolmentTileSwatch
            layoutParams = LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(12) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(SpeakerColorPicker.colorForSlot(context, tile))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val name = AppCompatEditText(context).apply {
            id = R.id.enrolmentTileName
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            hint = context.getString(R.string.enrolment_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 1
            setSingleLine()
            setText(EnrolmentSession.names[tile] ?: "")
            doAfterTextChanged { text ->
                val value = text?.toString()?.trim().orEmpty()
                if (value.isEmpty()) EnrolmentSession.names.remove(tile) else EnrolmentSession.names[tile] = value
                refresh(tile)
            }
        }
        val record = MaterialButton(context, null, MaterialR.attr.materialIconButtonStyle).apply {
            id = R.id.enrolmentTileRecord
            setIconResource(R.drawable.ic_mic_24)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setOnClickListener { onRecord?.invoke(tile) }
        }
        val clear = MaterialButton(context, null, MaterialR.attr.materialIconButtonStyle).apply {
            id = R.id.enrolmentTileClear
            setIconResource(R.drawable.ic_close_24)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setOnClickListener {
                EnrolmentSession.clearTile(tile)
                name.setText("")
                showStatus(tile, null)
                refresh(tile)
                onCleared?.invoke(tile)
            }
        }
        line.addView(swatch)
        line.addView(name)
        line.addView(record)
        line.addView(clear)
        val status = TextView(context).apply {
            id = R.id.enrolmentTileStatus
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
            visibility = View.GONE
            setPadding(dp(28), 0, 0, dp(4))
        }
        row.addView(line)
        row.addView(status)
        return row
    }
}
