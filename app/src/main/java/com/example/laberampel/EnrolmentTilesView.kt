package com.example.laberampel

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Parcelable
import android.text.InputType
import android.util.AttributeSet
import android.util.SparseArray
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.os.BundleCompat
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

    /**
     * The tiles' state is [EnrolmentSession]'s, not the platform's (DEVELOPMENT_PLAN.md §41.1).
     *
     * Every row is built by the same code, so all of them carry the same
     * [R.id.enrolmentTileName] -- and the view-state map a configuration change saves into is
     * keyed by view id, so letting the platform save the children keeps one tile's text and hands
     * that single copy back to every tile, whose watcher then writes it into [EnrolmentSession]:
     * three names became three copies of the last one on every rotation. Freezing and thawing
     * self only is the right answer rather than a workaround, because [EnrolmentSession] survives
     * a configuration change on its own (RAM, process-scoped, §34.4) and [setTileCount] rebuilds
     * every row from it -- there is nothing for the platform to restore that is not already there.
     */
    override fun dispatchSaveInstanceState(container: SparseArray<Parcelable>) {
        dispatchFreezeSelfOnly(container)
    }

    override fun dispatchRestoreInstanceState(container: SparseArray<Parcelable>) {
        dispatchThawSelfOnly(container)
    }

    /**
     * Saves which tile the caret was in, because the shared id misplaces that too: the window
     * restores focus with a plain `findViewById` of the focused view's id, which finds the *first*
     * tile whatever tile the user was typing in, so after a rotation the keyboard would come back
     * pointing at Speaker 1 and the next letters would land on the wrong person (§41.1).
     */
    override fun onSaveInstanceState(): Parcelable {
        val focusedTile = (0 until childCount).firstOrNull { nameField(it)?.hasFocus() == true }
        return Bundle().apply {
            putParcelable(STATE_SUPER, super.onSaveInstanceState())
            putInt(STATE_FOCUSED_TILE, focusedTile ?: NO_TILE)
            putInt(STATE_CARET, focusedTile?.let { nameField(it)?.selectionEnd } ?: NO_TILE)
        }
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        val bundle = state as? Bundle
        if (bundle == null) {
            super.onRestoreInstanceState(state)
            return
        }
        super.onRestoreInstanceState(BundleCompat.getParcelable(bundle, STATE_SUPER, Parcelable::class.java))
        val tile = bundle.getInt(STATE_FOCUSED_TILE, NO_TILE)
        if (tile == NO_TILE) return
        val caret = bundle.getInt(STATE_CARET, NO_TILE)
        // The window's own focus pass runs *after* this one and would take the focus to the first
        // tile, so claim it back once that pass is over rather than fighting it inside it.
        post {
            nameField(tile)?.apply {
                requestFocus()
                if (caret >= 0) setSelection(minOf(caret, text?.length ?: 0))
            }
        }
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

    private fun nameField(tile: Int): AppCompatEditText? = getChildAt(tile)?.findViewById(R.id.enrolmentTileName)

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
        nameField(tile)?.isEnabled = tilesEnabled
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

    private companion object {
        const val STATE_SUPER = "super"
        const val STATE_FOCUSED_TILE = "focusedTile"
        const val STATE_CARET = "caret"
        const val NO_TILE = -1
    }
}
