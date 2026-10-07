package com.example.laberampel

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/**
 * What the "say your name" tiles show (DEVELOPMENT_PLAN.md §34.4, §46.4): a Compose-observable
 * mirror of [EnrolmentSession], which stays the source of truth -- RAM only, process-scoped, so
 * it survives a configuration change on its own and never touches saved instance state (a Bundle
 * the platform may write to disk; an embedding must never be, §34.4). Held by [MainViewModel], so
 * the recording progress and status lines survive a rotation too.
 *
 * §41.1's lesson is built in rather than worked around: every tile reads its own name from
 * [EnrolmentSession] by tile index, so there is no shared view id to hand one tile's text to all
 * of them. [EnrolmentTilesStateTest] pins that on the JVM.
 */
class EnrolmentTilesState {

    /** Tile -> trimmed name, the same content as [EnrolmentSession.names]. */
    val names: SnapshotStateMap<Int, String> = mutableStateMapOf<Int, String>().also { it.putAll(EnrolmentSession.names) }

    /** Tiles with a recorded seed. */
    var enrolledTiles: Set<Int> by mutableStateOf(EnrolmentSession.seeds.keys.toSet())
        private set

    var recordingTile: Int? by mutableStateOf(null)
        private set

    var recordingSpeechMs: Long by mutableLongStateOf(0L)
        private set

    /** Tile -> one-line result ("Got it", a failure, the permission hint); absent = no line. */
    val statuses: SnapshotStateMap<Int, String> = mutableStateMapOf()

    /** Tile -> what its field shows: the raw text (trailing space included) and the caret. The
     * session holds the trimmed name; a tile without an entry here shows the session's name. */
    val fields: SnapshotStateMap<Int, TextFieldValue> = mutableStateMapOf()

    /** The tile whose field has the caret right now, or [NO_TILE]. Kept live by the composable. */
    var focusedTile: Int by mutableIntStateOf(NO_TILE)

    private var frozenFocus: Int = NO_TILE
    private var pendingFocusRestore: Int = NO_TILE

    fun fieldValue(tile: Int): TextFieldValue =
        fields[tile] ?: names[tile].orEmpty().let { TextFieldValue(it, TextRange(it.length)) }

    fun onFieldChange(tile: Int, value: TextFieldValue) {
        fields[tile] = value
        setName(tile, value.text)
    }

    /**
     * Rotation (§41.1), in three steps the Activity drives: at `onSaveInstanceState` the focus is
     * frozen -- that is before the teardown takes it away; when the next Activity is created *with*
     * saved state the frozen value is armed; the new composition then takes it once and asks that
     * tile for focus. A freeze with no recreation after it (the app just went to the background)
     * arms nothing, so a stale tile is never focused later.
     */
    fun freezeFocusForRestore() {
        frozenFocus = focusedTile
    }

    fun armFocusRestore() {
        pendingFocusRestore = frozenFocus
        frozenFocus = NO_TILE
    }

    /** The tile to focus once after a recreation; [NO_TILE] otherwise. */
    fun takeFocusRestore(): Int = pendingFocusRestore.also { pendingFocusRestore = NO_TILE }

    /** The field's raw text, trimmed into the session the way the old watcher did. */
    fun setName(tile: Int, raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) {
            EnrolmentSession.names.remove(tile)
            names.remove(tile)
        } else {
            EnrolmentSession.names[tile] = value
            names[tile] = value
        }
    }

    fun clearTile(tile: Int) {
        EnrolmentSession.clearTile(tile)
        names.remove(tile)
        fields.remove(tile)
        statuses.remove(tile)
        refreshEnrolled()
    }

    /** Re-reads which tiles have seeds, after a recording landed in [EnrolmentSession]. */
    fun refreshEnrolled() {
        enrolledTiles = EnrolmentSession.seeds.keys.toSet()
    }

    /** Marks one tile as recording (or none), with the speech collected so far for its caption. */
    fun setRecording(tile: Int?, speechMs: Long = 0L) {
        recordingTile = tile
        recordingSpeechMs = speechMs
        if (tile != null) statuses.remove(tile)
    }

    fun showStatus(tile: Int, message: String?) {
        if (message == null) statuses.remove(tile) else statuses[tile] = message
    }

    fun displayName(context: Context, tile: Int): String =
        names[tile]?.trim()?.ifEmpty { null } ?: context.getString(R.string.speaker_row_format, tile + 1)
}

/**
 * The "say your name" tiles on the setup screen (DEVELOPMENT_PLAN.md §34.4): one row per expected
 * speaker, following the count chips, each with the colour that slot will have, a name field, a
 * microphone button that becomes a check mark once a voice is recorded, and a clear button.
 * Recording itself goes through [onRecord], since it needs the permission flow the Activity owns.
 *
 * Rotation (§41.1): the fields' text and caret and the focused tile live in [EnrolmentTilesState],
 * which the ViewModel owns, so they survive the recreation on their own; the Activity freezes and
 * arms the focused tile around the recreation (see [EnrolmentTilesState.freezeFocusForRestore]),
 * and the new composition asks that tile for focus once it is up.
 */
@Composable
fun EnrolmentTiles(
    state: EnrolmentTilesState,
    tileCount: Int,
    enabled: Boolean,
    onRecord: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val requesters = remember(tileCount) { List(tileCount) { FocusRequester() } }
    LaunchedEffect(tileCount) {
        val restored = state.takeFocusRestore()
        if (restored in 0 until tileCount) requesters[restored].requestFocus()
    }

    Column(modifier) {
        for (tile in 0 until tileCount) {
            key(tile) {
                EnrolmentTile(
                    state = state,
                    tile = tile,
                    enabled = enabled,
                    onRecord = { onRecord(tile) },
                    focusRequester = requesters[tile],
                    onFocusChanged = { focused ->
                        if (focused) {
                            state.focusedTile = tile
                        } else if (state.focusedTile == tile) {
                            state.focusedTile = NO_TILE
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EnrolmentTile(
    state: EnrolmentTilesState,
    tile: Int,
    enabled: Boolean,
    onRecord: () -> Unit,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
) {
    val sessionName = state.names[tile]
    val fieldValue = state.fieldValue(tile)

    val enrolled = tile in state.enrolledTiles
    val recording = state.recordingTile == tile
    val name = sessionName?.trim()?.ifEmpty { null } ?: stringResource(R.string.speaker_row_format, tile + 1)
    val controlsEnabled = enabled && state.recordingTile == null
    val hasSomething = enrolled || !sessionName.isNullOrBlank()
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(
                Modifier
                    .padding(end = 12.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(colorResource(SpeakerColorPicker.PALETTE[tile % SpeakerColorPicker.PALETTE.size]))
                    .semantics { hideFromAccessibility() },
            )
            OutlinedTextField(
                value = fieldValue,
                onValueChange = { next -> state.onFieldChange(tile, next) },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .onFocusChanged { onFocusChanged(it.isFocused) }
                    .testTag(TestTags.ENROLMENT_TILE_NAME + tile),
                enabled = enabled,
                placeholder = { Text(stringResource(R.string.enrolment_name_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
            )
            IconButton(onClick = onRecord, enabled = controlsEnabled, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(if (enrolled && !recording) R.drawable.ic_check_24 else R.drawable.ic_mic_24),
                    contentDescription = stringResource(
                        if (enrolled) R.string.enrolment_redo_description else R.string.enrolment_record_description,
                        name,
                    ),
                    tint = if (enrolled) MaterialTheme.colorScheme.primary else subtle,
                )
            }
            if (hasSomething) {
                IconButton(
                    onClick = { state.clearTile(tile) },
                    enabled = controlsEnabled,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close_24),
                        contentDescription = stringResource(R.string.enrolment_clear_description, name),
                    )
                }
            } else {
                Spacer(Modifier.width(48.dp))
            }
        }
        val status = when {
            recording -> stringResource(R.string.enrolment_recording) + "  " + "%.1f s".format(state.recordingSpeechMs / 1000f)
            else -> state.statuses[tile]
        }
        if (status != null) {
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = subtle,
                modifier = Modifier.padding(start = 28.dp, bottom = 4.dp),
            )
        }
    }
}

/** "No tile": the focus tracker's and the restore hand-over's empty value. */
internal const val NO_TILE = -1
