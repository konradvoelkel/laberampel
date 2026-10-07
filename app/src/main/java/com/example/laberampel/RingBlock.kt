package com.example.laberampel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun RingBlock(vm: MainScreenModel, mode: SessionMode, visible: Map<Int, Long>, ringSize: Dp, legendTop: Dp) {
    val total = visible.values.sum().coerceAtLeast(1L)
    val slices = visible.entries.sortedBy { it.key }.map { (slot, ms) ->
        RingSlice(
            slot = slot,
            fraction = ms.toFloat() / total.toFloat(),
            color = vm.speakerColor(slot),
            turns = vm.session.turns[slot]?.turns ?: 0,
            isCurrent = vm.isSessionRunning && vm.session.currentSpeakerSlot == slot,
        )
    }
    val resources = LocalResources.current
    val description = if (slices.isEmpty()) {
        stringResource(R.string.ring_description_empty)
    } else {
        slices.joinToString("; ") {
            resources.getString(R.string.ring_description_item, vm.displayNameFor(it.slot), (it.fraction * 100).roundToInt(), it.turns)
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ShareRing(slices = slices, contentDescription = description, size = ringSize)
        Column(Modifier.fillMaxWidth().padding(top = legendTop)) {
            if (visible.isEmpty()) {
                Placeholder(stringResource(if (vm.isSessionRunning) R.string.speaker_warming_up else R.string.speaker_empty_state))
            } else {
                slices.forEach { slice -> key(slice.slot) { LegendRow(vm, mode, slice, visible.getValue(slice.slot)) } }
            }
        }
    }
}

@Composable
private fun LegendRow(vm: MainScreenModel, mode: SessionMode, slice: RingSlice, ms: Long) {
    val name = vm.displayNameFor(slice.slot)
    val renamable = mode == SessionMode.VOICES
    val description = if (renamable) stringResource(R.string.speaker_rename_content_description, name) else name
    val turns = vm.session.turns[slice.slot]
    val detail = stringResource(R.string.speaker_row_detail_format, formatDuration(ms), (slice.fraction * 100).roundToInt())
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (renamable) Modifier.clickable { vm.openRename(slice.slot) } else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(
            Modifier
                .padding(end = 12.dp)
                .size(14.dp)
                .clip(CircleShape)
                .background(Color(slice.color))
                .semantics { hideFromAccessibility() },
        )
        Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(
            if (turns != null) detail + "\n" + turnsLine(turns) else detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}

/**
 * The per-speaker bars (§29.4 W3), or the empty-state placeholder. Slots with less than
 * [SessionState.MIN_DISPLAYED_DURATION_MS] of speech are filtered out before rendering (§17), and
 * percentages are over the *visible* total so what is shown still sums to 100 %. Stable order by
 * slot, deliberately, rather than by share: a table-top display that reorders itself while people
 * are still talking is hard to read and easy to misread.
 */
