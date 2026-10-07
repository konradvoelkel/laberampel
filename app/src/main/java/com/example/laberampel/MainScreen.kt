@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.laberampel

import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the screen asks the Activity to do (Intents, permissions, the one outbound link). */
data class MainScreenActions(
    val onRecordTapped: () -> Unit,
    val onNewSession: () -> Unit,
    val onForTheRoom: () -> Unit,
    val onRationale: () -> Unit,
    val onOpenWebsite: () -> Unit,
    val onOpenLicenses: () -> Unit,
    val onEnrol: (tile: Int) -> Unit,
    val onAskMicAgain: () -> Unit,
    val onOpenAppSettings: () -> Unit,
)

/**
 * The app's one screen (DEVELOPMENT_PLAN.md §46.4): before / during / after a session as three
 * states of one composition (§29.4 W3). Portrait stacks the setup column over the list with the
 * record button as a floating action button; landscape -- the tabletop orientation -- puts the
 * setup/status column beside the list or the ring (§34.7), with the button inside the column.
 */
@Composable
fun MainScreen(vm: MainScreenModel, actions: MainScreenActions, modifier: Modifier = Modifier) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val snackbarHostState = remember { SnackbarHostState() }
    // LocalResources, not LocalContext: it follows configuration changes, so a snackbar after a
    // locale switch reads in the new language.
    val resources = LocalResources.current
    LaunchedEffect(resources) {
        vm.snackbars.receiveAsFlow().collect { res -> snackbarHostState.showSnackbar(resources.getString(res)) }
    }
    val mode = vm.effectiveMode()
    val tableView = vm.tableViewFor(isLandscape)

    Scaffold(
        modifier = modifier,
        topBar = { MainTopBar(vm, actions, mode, tableView, isLandscape) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = { if (!isLandscape) RecordButton(vm, actions.onRecordTapped) },
        floatingActionButtonPosition = FabPosition.Center,
    ) { padding ->
        if (isLandscape) {
            Row(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(top = 16.dp, bottom = 24.dp),
            ) {
                Column(Modifier.weight(1f).padding(end = 24.dp)) {
                    if (!vm.isSessionRunning && !vm.showingSummary()) SetupBlock(vm, actions, centered = false)
                    StatusRow(vm, Modifier.padding(top = 16.dp))
                    ElapsedBlock(vm, mode, centered = false, large = false)
                    RecordButton(vm, actions.onRecordTapped, Modifier.padding(top = 20.dp))
                    if (vm.showingSummary()) NewSessionButton(actions.onNewSession, Modifier.padding(top = 12.dp))
                    PrivacyNote(centered = false, Modifier.padding(top = 20.dp))
                }
                Column(Modifier.weight(1f)) {
                    ResultsBlock(vm, mode, tableView, ringSize = 220.dp, listLabelTop = 0.dp, legendTop = 12.dp)
                }
            }
        } else {
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(top = 20.dp, bottom = 96.dp),
            ) {
                if (!vm.isSessionRunning && !vm.showingSummary()) SetupBlock(vm, actions, centered = true)
                StatusRow(vm, Modifier.align(Alignment.CenterHorizontally).padding(top = 20.dp))
                ElapsedBlock(vm, mode, centered = true, large = true)
                ResultsBlock(vm, mode, tableView, ringSize = 260.dp, listLabelTop = 28.dp, legendTop = 16.dp)
                if (vm.showingSummary()) {
                    NewSessionButton(actions.onNewSession, Modifier.align(Alignment.CenterHorizontally).padding(top = 20.dp))
                }
                PrivacyNote(centered = true, Modifier.padding(top = 28.dp))
            }
        }
    }
    MainDialogs(vm, actions)
}

@Composable
private fun MainTopBar(vm: MainScreenModel, actions: MainScreenActions, mode: SessionMode, tableView: Boolean, isLandscape: Boolean) {
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        // One line, ellipsized, as the MaterialToolbar title was: on a narrow window a wrapped
        // app name would push the action icons about.
        title = { Text(stringResource(R.string.app_name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.testTag(TestTags.TOOLBAR),
        actions = {
            // The toggle reads as what it will switch *to*, and hides in the level-only mode,
            // which has no shares to draw a ring of (§34.7).
            if (mode != SessionMode.LEVEL_ONLY) {
                IconButton(onClick = { vm.toggleTableView(isLandscape) }) {
                    Icon(
                        painter = painterResource(if (tableView) R.drawable.ic_list_24 else R.drawable.ic_ring_24),
                        contentDescription = stringResource(if (tableView) R.string.action_list_view else R.string.action_table_view),
                    )
                }
            }
            IconButton(onClick = actions.onForTheRoom) {
                Icon(painterResource(R.drawable.ic_groups_24), contentDescription = stringResource(R.string.for_the_room_title))
            }
            // Settings is reachable at any time: the clustering threshold applies live to a
            // running session (§19); VAD sensitivity is disabled inside the dialog while running.
            IconButton(onClick = { vm.settingsOpen = true }, modifier = Modifier.testTag(TestTags.ACTION_SETTINGS)) {
                Icon(painterResource(R.drawable.ic_settings_24), contentDescription = stringResource(R.string.settings))
            }
            IconButton(onClick = { menuOpen = true }) {
                Icon(painterResource(R.drawable.ic_more_vert_24), contentDescription = stringResource(R.string.more_options))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.rationale_title)) },
                    onClick = {
                        menuOpen = false
                        actions.onRationale()
                    },
                )
            }
        },
    )
}

/** Start / Stop. The label doubles as the content description: Material 3's extended FAB keeps
 * its text out of the merged semantics, so without this TalkBack (and the tests) would find a
 * button with no name -- the same reason the View version set `contentDescription` by hand. */
@Composable
private fun RecordButton(vm: MainScreenModel, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val running = vm.isSessionRunning
    val label = stringResource(if (running) R.string.stop else R.string.record)
    ExtendedFloatingActionButton(
        text = { Text(label) },
        icon = { Icon(painterResource(if (running) R.drawable.ic_stop_24 else R.drawable.ic_mic_24), contentDescription = null) },
        onClick = onClick,
        modifier = modifier
            .testTag(TestTags.RECORD_BUTTON)
            .semantics { contentDescription = label },
    )
}

@Composable
private fun NewSessionButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalButton(onClick = onClick, modifier = modifier.testTag(TestTags.NEW_SESSION)) {
        Text(stringResource(R.string.new_session))
    }
}

@Composable
private fun PrivacyNote(centered: Boolean, modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.privacy_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        modifier = modifier.fillMaxWidth().testTag(TestTags.PRIVACY_NOTE),
    )
}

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
private fun SetupBlock(vm: MainScreenModel, actions: MainScreenActions, centered: Boolean) {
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
                    selected = vm.sessionMode == mode,
                    onClick = { vm.selectMode(mode) },
                    label = { Text(stringResource(modeLabel(mode))) },
                    enabled = mode != SessionMode.ADULTS_VS_CHILDREN || vm.classifierAvailable,
                )
            }
        }
        val description = stringResource(modeDescription(vm.sessionMode)) +
            if (!vm.classifierAvailable) "\n" + stringResource(R.string.mode_adults_vs_children_unavailable) else ""
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = subtle,
            textAlign = align,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )

        if (vm.sessionMode == SessionMode.VOICES) {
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
                    for (count in MainViewModel.MIN_SPEAKER_COUNT..MainViewModel.MAX_SPEAKER_COUNT) {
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
                    selected = vm.groupPreset,
                    onSelect = vm::applyPreset,
                    modifier = Modifier
                        .align(if (centered) Alignment.CenterHorizontally else Alignment.Start)
                        .padding(top = if (tight) 6.dp else 8.dp),
                )
                if (vm.groupPreset == GroupPreset.CUSTOM) {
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
        if (vm.sessionMode == SessionMode.LEVEL_ONLY) {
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

// ----- Status, elapsed -----------------------------------------------------------------------------

/** A microphone problem outranks speech/silence (§29.4 W4.2): reporting "silence" when the
 * platform is feeding us zeros would be a confident lie about the one thing this app measures. */
@Composable
private fun StatusRow(vm: MainScreenModel, modifier: Modifier = Modifier) {
    val status = when {
        !vm.isSessionRunning && vm.permissionDenied -> R.string.status_permission_denied
        !vm.isSessionRunning -> R.string.status_stopped
        vm.captureHealth == AudioCaptureService.CaptureHealth.FAILED -> R.string.status_mic_failed
        vm.captureHealth == AudioCaptureService.CaptureHealth.SILENCED -> R.string.status_mic_silenced
        else -> R.string.status_listening
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (vm.isSessionRunning && vm.captureHealth == AudioCaptureService.CaptureHealth.OK) {
            ListeningIndicator(vm.isSpeechDetected, Modifier.padding(end = 8.dp))
        }
        Text(stringResource(status), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag(TestTags.STATUS))
    }
}

/** The speech/silence state as an indicator rather than words (§32): breathing slowly while
 * quiet, solid and coloured while someone is speaking; the state still reaches TalkBack through
 * the content description. */
@Composable
private fun ListeningIndicator(speech: Boolean, modifier: Modifier = Modifier) {
    val pulse by rememberInfiniteTransition(label = "listening").animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "alpha",
    )
    Icon(
        painter = painterResource(R.drawable.ic_mic_24),
        contentDescription = stringResource(if (speech) R.string.listening_indicator_speech else R.string.listening_indicator_silence),
        tint = if (speech) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.size(20.dp).alpha(if (speech) 1f else pulse),
    )
}

/** The elapsed-time block for the three screens (§32): hidden before a session, "session time"
 * while it runs, frozen with the speech total in the summary -- or, after a level-only session,
 * with the share of it spent above the line (§34.5). */
@Composable
private fun ColumnScope.ElapsedBlock(vm: MainScreenModel, mode: SessionMode, centered: Boolean, large: Boolean) {
    val showingSummary = vm.showingSummary()
    if (!vm.isSessionRunning && !showingSummary) return
    val ms = if (vm.isSessionRunning) vm.liveElapsedMs else vm.lastKnownElapsedMs
    val horizontal = if (centered) Alignment.CenterHorizontally else Alignment.Start
    val style = if (large) MaterialTheme.typography.displayLarge else MaterialTheme.typography.displayMedium
    Text(
        MainViewModel.formatDuration(ms),
        style = style.copy(fontWeight = FontWeight.Light),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.align(horizontal).padding(top = if (large) 12.dp else 8.dp),
    )
    val caption = when {
        vm.isSessionRunning -> stringResource(R.string.elapsed_caption_running)
        mode == SessionMode.LEVEL_ONLY -> stringResource(
            R.string.elapsed_caption_level_summary,
            (vm.lastKnownAboveLineFraction * 100).roundToInt(),
        )
        else -> {
            val speechMs = vm.lastKnownDurations.filterValues { it >= MainViewModel.MIN_DISPLAYED_DURATION_MS }.values.sum()
            stringResource(R.string.elapsed_caption_summary, MainViewModel.formatDuration(speechMs))
        }
    }
    Text(
        caption,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.align(horizontal),
    )
}

// ----- Results: level meter, ring, list -----------------------------------------------------------

@Composable
private fun ResultsBlock(vm: MainScreenModel, mode: SessionMode, tableView: Boolean, ringSize: Dp, listLabelTop: Dp, legendTop: Dp) {
    if (vm.isSessionRunning && vm.lastRunMode == SessionMode.LEVEL_ONLY) LevelBlock(vm)
    if (vm.showingSummary() && vm.lastKnownDurations.isNotEmpty()) {
        Text(
            stringResource(R.string.speaker_summary_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = listLabelTop),
        )
    }
    // Nothing per person to show in level-only mode: the meter (running) or the caption (summary).
    if (mode == SessionMode.LEVEL_ONLY) return
    val visible = remember(vm.lastKnownDurations) {
        vm.lastKnownDurations.filterValues { it >= MainViewModel.MIN_DISPLAYED_DURATION_MS }
    }
    if (tableView) RingBlock(vm, mode, visible, ringSize, legendTop) else SpeakerList(vm, mode, visible)
}

/** Level-only mode (§34.5): the big meter, its band label and the one button. The band is
 * derived so the label recomposes when the band changes, not on every level sample. */
@Composable
private fun LevelBlock(vm: MainScreenModel) {
    val band by remember { derivedStateOf { LevelMeter.bandFor(vm.lastKnownLevelDb, vm.tooLoudLineDb) } }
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
            levelDb = { vm.lastKnownLevelDb },
            lineDb = vm.tooLoudLineDb,
            contentDescription = stringResource(R.string.level_meter_description, label),
        )
        Text(label, style = MaterialTheme.typography.headlineMedium, color = bandColor, modifier = Modifier.padding(top = 12.dp))
        FilledTonalButton(onClick = vm::setTooLoudLineToCurrentLevel, modifier = Modifier.padding(top = 16.dp)) {
            Text(stringResource(R.string.level_too_loud_button))
        }
    }
}

@Composable
private fun Placeholder(text: String, subtle: Boolean = false) {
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
private fun turnsLine(stats: TurnTracker.Stats): String =
    pluralStringResource(R.plurals.speaker_row_turns, stats.turns, stats.turns, MainViewModel.formatDuration(stats.longestTurnMs))

/** The table view (§34.7): arcs on the ring, names in a legend below it. */
@Composable
private fun RingBlock(vm: MainScreenModel, mode: SessionMode, visible: Map<Int, Long>, ringSize: Dp, legendTop: Dp) {
    val total = visible.values.sum().coerceAtLeast(1L)
    val slices = visible.entries.sortedBy { it.key }.map { (slot, ms) ->
        RingSlice(
            slot = slot,
            fraction = ms.toFloat() / total.toFloat(),
            color = vm.speakerColor(slot),
            turns = vm.lastKnownTurns[slot]?.turns ?: 0,
            isCurrent = vm.isSessionRunning && vm.currentSpeakerSlot == slot,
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
    val turns = vm.lastKnownTurns[slice.slot]
    val detail = stringResource(R.string.speaker_row_detail_format, MainViewModel.formatDuration(ms), (slice.fraction * 100).roundToInt())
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
 * [MainViewModel.MIN_DISPLAYED_DURATION_MS] of speech are filtered out before rendering (§17), and
 * percentages are over the *visible* total so what is shown still sums to 100 %. Stable order by
 * slot, deliberately, rather than by share: a table-top display that reorders itself while people
 * are still talking is hard to read and easy to misread.
 */
@Composable
private fun SpeakerList(vm: MainScreenModel, mode: SessionMode, visible: Map<Int, Long>) {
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
        if (vm.lastKnownDurations.size >= OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS) {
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
    val speaking = vm.isSessionRunning && vm.currentSpeakerSlot == slot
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
                    stringResource(R.string.speaker_row_detail_format, MainViewModel.formatDuration(ms), (fraction * 100).roundToInt()),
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
            vm.lastKnownTurns[slot]?.let { SubtleLine(turnsLine(it)) }
            val relative = vm.lastKnownLoudness[slot]
            if (vm.showLoudness(mode) && relative != null && abs(relative) >= LoudnessMeter.SHOW_ABOVE_DB) {
                SubtleLine(
                    stringResource(
                        if (relative > 0) R.string.speaker_row_louder_format else R.string.speaker_row_quieter_format,
                        abs(relative).roundToInt(),
                    ),
                )
            }
            if (slot in vm.blendedSlots) SubtleLine(stringResource(R.string.speaker_row_might_be_two_people))
            if (slot in vm.quietSlots) SubtleLine(stringResource(R.string.speaker_row_quiet_hint))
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

@Composable
private fun SubtleLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}
