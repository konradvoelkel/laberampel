@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.laberampel

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.receiveAsFlow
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
    val ms = if (vm.isSessionRunning) vm.session.liveElapsedMs else vm.session.elapsedMs
    val horizontal = if (centered) Alignment.CenterHorizontally else Alignment.Start
    val style = if (large) MaterialTheme.typography.displayLarge else MaterialTheme.typography.displayMedium
    Text(
        formatDuration(ms),
        style = style.copy(fontWeight = FontWeight.Light),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.align(horizontal).padding(top = if (large) 12.dp else 8.dp),
    )
    val caption = when {
        vm.isSessionRunning -> stringResource(R.string.elapsed_caption_running)
        mode == SessionMode.LEVEL_ONLY -> stringResource(
            R.string.elapsed_caption_level_summary,
            (vm.session.aboveLineFraction * 100).roundToInt(),
        )
        else -> {
            val speechMs = vm.session.durations.filterValues { it >= SessionState.MIN_DISPLAYED_DURATION_MS }.values.sum()
            stringResource(R.string.elapsed_caption_summary, formatDuration(speechMs))
        }
    }
    Text(
        caption,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.align(horizontal),
    )
}
