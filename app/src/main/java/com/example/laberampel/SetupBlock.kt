package com.example.laberampel

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// ----- Setup ("before") -----------------------------------------------------------------------------

@StringRes
private fun modeLabel(mode: SessionMode): Int = when (mode) {
    SessionMode.VOICES -> R.string.mode_voices
    SessionMode.ADULTS_VS_CHILDREN -> R.string.mode_adults_vs_children
    SessionMode.LEVEL_ONLY -> R.string.mode_level_only
}

@StringRes
private fun modeDescription(mode: SessionMode): Int = when (mode) {
    SessionMode.VOICES -> R.string.mode_voices_description
    SessionMode.ADULTS_VS_CHILDREN -> R.string.mode_adults_vs_children_description
    SessionMode.LEVEL_ONLY -> R.string.mode_level_only_description
}

/** The group presets (§34.3), on the setup screen and again in the Settings dialog. */
@Composable
fun PresetChips(selected: GroupPreset, onSelect: (GroupPreset) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            GroupPreset.ADULTS to R.string.preset_adults,
            GroupPreset.MIXED to R.string.preset_mixed,
            GroupPreset.CHILDREN to R.string.preset_children,
        ).forEach { (preset, label) ->
            FilterChip(selected = selected == preset, onClick = { onSelect(preset) }, label = { Text(stringResource(label)) })
        }
    }
}

/**
 * The setup block (§29.4 W3): the mode row (§34.2) with one line saying what the chosen mode does,
 * then -- in Voices mode -- the question, the count chips, the group presets (§34.3) and the
 * enrolment tiles (§34.4); in level-only mode, one hint instead.
 */
@Composable
internal fun SetupBlock(vm: MainScreenModel, actions: MainScreenActions, centered: Boolean) {
    val align = if (centered) TextAlign.Center else TextAlign.Start
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant
    val tight = !centered
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.setup_mode_label),
            style = MaterialTheme.typography.titleMedium,
            textAlign = align,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = if (tight) 6.dp else 8.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SessionMode.entries.forEach { mode ->
                FilterChip(
                    selected = vm.settings.sessionMode == mode,
                    onClick = { vm.selectMode(mode) },
                    label = { Text(stringResource(modeLabel(mode))) },
                    enabled = mode != SessionMode.ADULTS_VS_CHILDREN || vm.classifierAvailable,
                )
            }
        }
        val description = stringResource(modeDescription(vm.settings.sessionMode)) +
            if (!vm.classifierAvailable) "\n" + stringResource(R.string.mode_adults_vs_children_unavailable) else ""
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = subtle,
            textAlign = align,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )

        if (vm.settings.sessionMode == SessionMode.VOICES) {
            Column(Modifier.fillMaxWidth().padding(top = if (tight) 16.dp else 20.dp)) {
                Text(
                    stringResource(R.string.setup_headline),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = align,
                    modifier = Modifier.fillMaxWidth().testTag(TestTags.SETUP_HEADLINE),
                )
                Text(
                    stringResource(R.string.setup_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = subtle,
                    textAlign = align,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                // One chip per plausible group size instead of a +/- stepper (§29.4 W3). The
                // range stays tied to OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS; the count is read
                // only when a session starts, hence the chips being disabled while running.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = if (tight) 12.dp else 16.dp)
                        .horizontalScroll(rememberScrollState())
                        .testTag(TestTags.SPEAKER_COUNT_CHIPS),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (count in SessionStart.MIN_SPEAKER_COUNT..SessionStart.MAX_SPEAKER_COUNT) {
                        val description = pluralStringResource(R.plurals.speaker_count_chip_description, count, count)
                        FilterChip(
                            selected = vm.speakerCount == count,
                            onClick = { vm.selectSpeakerCount(count) },
                            label = { Text(count.toString(), style = MaterialTheme.typography.titleMedium) },
                            enabled = !vm.isSessionRunning,
                            modifier = Modifier
                                .testTag(TestTags.SPEAKER_COUNT_CHIP + count)
                                .semantics { contentDescription = description },
                        )
                    }
                }
                Text(
                    stringResource(R.string.setup_preset_label),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = align,
                    modifier = Modifier.fillMaxWidth().padding(top = if (tight) 16.dp else 20.dp),
                )
                PresetChips(
                    selected = vm.settings.groupPreset,
                    onSelect = vm::applyPreset,
                    modifier = Modifier
                        .align(if (centered) Alignment.CenterHorizontally else Alignment.Start)
                        .padding(top = if (tight) 6.dp else 8.dp),
                )
                if (vm.settings.groupPreset == GroupPreset.CUSTOM) {
                    Text(
                        stringResource(R.string.preset_custom_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = subtle,
                        textAlign = align,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
                Text(
                    stringResource(R.string.enrolment_label),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().padding(top = if (tight) 20.dp else 24.dp),
                )
                Text(
                    stringResource(R.string.enrolment_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = subtle,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
                EnrolmentTiles(
                    state = vm.enrolment,
                    tileCount = vm.speakerCount,
                    enabled = !vm.isSessionRunning,
                    onRecord = actions.onEnrol,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        }
        if (vm.settings.sessionMode == SessionMode.LEVEL_ONLY) {
            Text(
                stringResource(R.string.level_setup_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = subtle,
                textAlign = align,
                modifier = Modifier.fillMaxWidth().padding(top = if (tight) 12.dp else 16.dp),
            )
        }
    }
}
