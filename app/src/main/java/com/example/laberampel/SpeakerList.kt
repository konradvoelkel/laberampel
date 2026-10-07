package com.example.laberampel

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SpeakerList(vm: MainScreenModel, mode: SessionMode, visible: Map<Int, Long>) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (visible.isEmpty()) {
            Placeholder(stringResource(if (vm.isSessionRunning) R.string.speaker_warming_up else R.string.speaker_empty_state))
            return
        }
        val total = visible.values.sum().coerceAtLeast(1L)
        visible.entries.sortedBy { it.key }.forEach { (slot, ms) ->
            key(slot) { SpeakerCard(vm, mode, slot, ms, ms.toFloat() / total.toFloat()) }
        }
        if (mode != SessionMode.VOICES) return
        // Two different situations, two different honest messages (§29.4 W2): the count is a
        // prior now, so exceeding the person's own estimate is information, not a limit being
        // hit; only the absolute hard limit folds new voices into the nearest slot.
        if (vm.session.durations.size >= OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS) {
            Placeholder(stringResource(R.string.speaker_limit_reached_hint, OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS), subtle = true)
        } else if (visible.size > vm.speakerCount) {
            Placeholder(stringResource(R.string.speaker_more_than_expected_hint), subtle = true)
        }
    }
}

/** One speaker's card: name, time and share, the bar in the speaker's colour (gliding, not
 * jumping), the current speaker outlined in their own colour, then the turns line, the loudness
 * marker (§34.5) and the two advisory hints (§30.11, §34.5). */
@Composable
private fun SpeakerCard(vm: MainScreenModel, mode: SessionMode, slot: Int, ms: Long, fraction: Float) {
    val renamable = mode == SessionMode.VOICES
    val speaking = vm.isSessionRunning && vm.session.currentSpeakerSlot == slot
    val color = Color(vm.speakerColor(slot))
    val name = vm.displayNameFor(slot)
    val description = if (renamable) stringResource(R.string.speaker_rename_content_description, name) else name
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant
    val border = BorderStroke(if (speaking) 2.dp else 1.dp, if (speaking) color else MaterialTheme.colorScheme.outlineVariant)
    val cardModifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 12.dp)
        .semantics(mergeDescendants = true) { contentDescription = description }
    val content: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 14.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    if (renamable) {
                        Icon(
                            painterResource(R.drawable.ic_edit_24),
                            contentDescription = null,
                            tint = subtle,
                            modifier = Modifier.padding(start = 6.dp).size(16.dp),
                        )
                    }
                }
                Text(
                    stringResource(R.string.speaker_row_detail_format, formatDuration(ms), (fraction * 100).roundToInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = subtle,
                )
            }
            val animated by animateFloatAsState(fraction.coerceIn(0f, 1f), label = "share")
            LinearProgressIndicator(
                progress = { animated },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                color = color,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
            vm.session.turns[slot]?.let { SubtleLine(turnsLine(it)) }
            val relative = vm.session.loudness[slot]
            if (vm.settings.showLoudness(mode) && relative != null && abs(relative) >= LoudnessMeter.SHOW_ABOVE_DB) {
                SubtleLine(
                    stringResource(
                        if (relative > 0) R.string.speaker_row_louder_format else R.string.speaker_row_quieter_format,
                        abs(relative).roundToInt(),
                    ),
                )
            }
            if (slot in vm.session.blendedSlots) SubtleLine(stringResource(R.string.speaker_row_might_be_two_people))
            if (slot in vm.session.quietSlots) SubtleLine(stringResource(R.string.speaker_row_quiet_hint))
        }
    }
    val shape = RoundedCornerShape(12.dp)
    val colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface)
    if (renamable) {
        OutlinedCard(onClick = { vm.openRename(slot) }, modifier = cardModifier, shape = shape, colors = colors, border = border, content = content)
    } else {
        OutlinedCard(modifier = cardModifier, shape = shape, colors = colors, border = border, content = content)
    }
}
