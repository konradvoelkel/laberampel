package com.example.laberampel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ----- Results: level meter, ring, list -----------------------------------------------------------

@Composable
internal fun ResultsBlock(vm: MainScreenModel, mode: SessionMode, tableView: Boolean, ringSize: Dp, listLabelTop: Dp, legendTop: Dp) {
    if (vm.isSessionRunning && vm.session.lastRunMode == SessionMode.LEVEL_ONLY) LevelBlock(vm)
    if (vm.showingSummary() && vm.session.durations.isNotEmpty()) {
        Text(
            stringResource(R.string.speaker_summary_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = listLabelTop),
        )
    }
    // Nothing per person to show in level-only mode: the meter (running) or the caption (summary).
    if (mode == SessionMode.LEVEL_ONLY) return
    val visible = remember(vm.session.durations) {
        vm.session.durations.filterValues { it >= SessionState.MIN_DISPLAYED_DURATION_MS }
    }
    if (tableView) RingBlock(vm, mode, visible, ringSize, legendTop) else SpeakerList(vm, mode, visible)
}

/** Level-only mode (§34.5): the big meter, its band label and the one button. The band is
 * derived so the label recomposes when the band changes, not on every level sample. */
@Composable
private fun LevelBlock(vm: MainScreenModel) {
    val band by remember { derivedStateOf { LevelMeter.bandFor(vm.session.levelDb, vm.settings.tooLoudLineDb) } }
    val label = stringResource(
        when (band) {
            LevelMeter.Band.BELOW -> R.string.level_band_below
            LevelMeter.Band.NEAR -> R.string.level_band_near
            LevelMeter.Band.ABOVE -> R.string.level_band_above
        },
    )
    val bandColor = colorResource(
        when (band) {
            LevelMeter.Band.BELOW -> R.color.level_below
            LevelMeter.Band.NEAR -> R.color.level_near
            LevelMeter.Band.ABOVE -> R.color.level_above
        },
    )
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LevelMeterBar(
            levelDb = { vm.session.levelDb },
            lineDb = vm.settings.tooLoudLineDb,
            contentDescription = stringResource(R.string.level_meter_description, label),
        )
        Text(label, style = MaterialTheme.typography.headlineMedium, color = bandColor, modifier = Modifier.padding(top = 12.dp))
        FilledTonalButton(onClick = vm::setTooLoudLineToCurrentLevel, modifier = Modifier.padding(top = 16.dp)) {
            Text(stringResource(R.string.level_too_loud_button))
        }
    }
}

@Composable
internal fun Placeholder(text: String, subtle: Boolean = false) {
    // Centred to match the status line and privacy note above it: these placeholders are read at
    // arm's length across a table, where a single left-aligned line under centred text reads as a
    // layout mistake (§29.4 W3).
    Text(
        text,
        style = if (subtle) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = if (subtle) 8.dp else 0.dp),
    )
}

@Composable
internal fun turnsLine(stats: TurnTracker.Stats): String =
    pluralStringResource(R.plurals.speaker_row_turns, stats.turns, stats.turns, formatDuration(stats.longestTurnMs))

/** The table view (§34.7): arcs on the ring, names in a legend below it. */
@Composable
internal fun SubtleLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}
