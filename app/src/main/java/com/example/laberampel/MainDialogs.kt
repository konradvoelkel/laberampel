package com.example.laberampel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.konovalov.vad.silero.config.Mode

/** Every dialog the main screen can show, driven by [MainViewModel]'s dialog state. */
@Composable
fun MainDialogs(vm: MainScreenModel, actions: MainScreenActions) {
    if (vm.settingsOpen) SettingsDialog(vm, actions)
    vm.renameSlot?.let { slot -> RenameSpeakerDialog(vm, slot) }
    when (val overlay = vm.overlay) {
        null -> Unit
        MainOverlay.ColorPicker -> SpeakerColorPickerDialog(
            title = stringResource(R.string.speaker_color_picker_title, vm.renameCurrentDisplayName()),
            selectedColor = vm.renameSlot?.let { vm.speakerColor(it) },
            onDismiss = vm::closeOverlay,
            onPicked = vm::pickColor,
        )
        is MainOverlay.Consent -> RememberSpeakerConsentDialog(overlay.name, onDismiss = vm::closeOverlay, onConfirm = vm::confirmRemember)
        is MainOverlay.Forget -> AlertDialog(
            onDismissRequest = vm::closeOverlay,
            title = { Text(stringResource(R.string.speaker_forget_title, overlay.name)) },
            text = { Text(stringResource(R.string.speaker_forget_body, overlay.name)) },
            confirmButton = { TextButton(onClick = vm::confirmForget, modifier = Modifier.testTag(TestTags.FORGET_CONFIRM)) { Text(stringResource(R.string.speaker_forget_confirm)) } },
            dismissButton = { TextButton(onClick = vm::closeOverlay) { Text(stringResource(R.string.settings_cancel)) } },
        )
        MainOverlay.RememberLimit -> AlertDialog(
            onDismissRequest = vm::closeOverlay,
            text = { Text(stringResource(R.string.remember_speaker_limit_reached, SpeakerProfileStore.MAX_PROFILES)) },
            confirmButton = { TextButton(onClick = vm::closeOverlay) { Text(stringResource(R.string.ok)) } },
        )
        MainOverlay.WipeConfirm -> AlertDialog(
            onDismissRequest = vm::closeOverlay,
            title = { Text(stringResource(R.string.settings_wipe_remembered_speakers_confirm_title)) },
            text = { Text(stringResource(R.string.settings_wipe_remembered_speakers_confirm_body)) },
            confirmButton = { TextButton(onClick = vm::wipeRememberedSpeakers) { Text(stringResource(R.string.settings_wipe_confirm_action)) } },
            dismissButton = { TextButton(onClick = vm::closeOverlay) { Text(stringResource(R.string.settings_cancel)) } },
        )
        // The microphone was refused (§40): say what is missing, why the app needs it, and how to
        // change the answer. Once a denial is permanent Android will never prompt again, so the
        // only remaining route is the app's own settings page; while it is not, asking again is
        // the cheaper offer.
        is MainOverlay.MicDenied -> AlertDialog(
            onDismissRequest = vm::closeOverlay,
            title = { Text(stringResource(R.string.mic_permission_denied_title)) },
            text = {
                Text(stringResource(if (overlay.canAskAgain) R.string.mic_permission_denied_body else R.string.mic_permission_denied_settings_body))
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.closeOverlay()
                    if (overlay.canAskAgain) actions.onAskMicAgain() else actions.onOpenAppSettings()
                }) {
                    Text(stringResource(if (overlay.canAskAgain) R.string.ask_again else R.string.open_app_settings))
                }
            },
            dismissButton = { TextButton(onClick = vm::closeOverlay) { Text(stringResource(R.string.not_now)) } },
        )
        // §50: the store moved off Jetpack Security and the old one could not be read any more.
        MainOverlay.StoragePurged -> AlertDialog(
            onDismissRequest = vm::closeOverlay,
            title = { Text(stringResource(R.string.remembered_speakers_model_changed_title)) },
            text = { Text(stringResource(R.string.remembered_speakers_storage_changed_body)) },
            confirmButton = { TextButton(onClick = vm::closeOverlay) { Text(stringResource(R.string.ok)) } },
        )
        // §30.9: saved voices from the previous model were deleted; saying so is part of the deal.
        is MainOverlay.ProfilesPurged -> AlertDialog(
            onDismissRequest = vm::closeOverlay,
            title = { Text(stringResource(R.string.remembered_speakers_model_changed_title)) },
            text = { Text(pluralStringResource(R.plurals.remembered_speakers_model_changed_body, overlay.count, overlay.count)) },
            confirmButton = { TextButton(onClick = vm::closeOverlay) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/** A 48 dp checkbox row with its label as the touch target. */
@Composable
private fun CheckboxRow(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp))
    }
}

/** A 48 dp radio row with its label as the touch target. */
@Composable
private fun RadioRow(text: String, selected: Boolean, onSelect: () -> Unit, enabled: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = modifier)
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/**
 * Settings (DEVELOPMENT_PLAN.md §19, §34.3, §41.2, §43): VAD sensitivity (next session only, so
 * disabled while running), the group presets and the knob they drive (live while running,
 * otherwise committed by Save), remembered speakers, dimming, loudness, the chime, the site, the
 * licences, and in debug builds the profiler toggle and the capture-source selector. The body
 * scrolls, so the last control is reachable in a landscape window (§41.2).
 */
@Composable
private fun SettingsDialog(vm: MainScreenModel, actions: MainScreenActions) {
    val running = vm.isSessionRunning
    var draftVadMode by rememberSaveable { mutableStateOf(vm.settings.vadMode.name) }
    var draftKnob by rememberSaveable { mutableFloatStateOf(vm.settings.clusteringThreshold) }
    // A preset chosen here or on the setup screen moves the knob (§34.3); a live knob turn moves
    // the stored threshold, which this also follows.
    LaunchedEffect(vm.settings.clusteringThreshold) { draftKnob = vm.settings.clusteringThreshold }
    LaunchedEffect(Unit) { vm.speakers.refreshRememberedCount() }
    val close = { vm.settingsOpen = false }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            SettingsDialogBody(
                vm = vm,
                actions = actions,
                draftVadMode = draftVadMode,
                onVadMode = { draftVadMode = it },
                draftKnob = draftKnob,
                onKnob = { value ->
                    draftKnob = value
                    // Live: applies to a running session immediately, not gated behind Save
                    // the way VAD mode is (§19).
                    vm.knobTurnedWhileRunning(value)
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    vm.commitSettings(Mode.valueOf(draftVadMode), draftKnob)
                    close()
                },
                modifier = Modifier.testTag(TestTags.SETTINGS_SAVE),
            ) {
                Text(stringResource(R.string.settings_save))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    vm.resetSettings()
                    close()
                }) {
                    Text(stringResource(R.string.settings_reset))
                }
                TextButton(onClick = close) { Text(stringResource(R.string.settings_cancel)) }
            }
        },
    )
}

/** The settings dialog's scrolling body, on its own so a screenshot test can render it. */
@Composable
internal fun SettingsDialogBody(
    vm: MainScreenModel,
    actions: MainScreenActions,
    draftVadMode: String,
    onVadMode: (String) -> Unit,
    draftKnob: Float,
    onKnob: (Float) -> Unit,
) {
    val running = vm.isSessionRunning
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .testTag(TestTags.SETTINGS_SCROLL),
    ) {
        SectionTitle(stringResource(R.string.settings_vad_sensitivity_label))
        // VAD sensitivity is read only at AudioCaptureService.onStartCommand -- a
        // mid-session change would do nothing, so the control stays disabled while running.
        Column(Modifier.selectableGroup().padding(top = 4.dp).testTag(TestTags.SETTINGS_VAD_GROUP)) {
            AppSettings.SELECTABLE_VAD_MODES.forEach { mode ->
                RadioRow(
                    text = stringResource(
                        when (mode) {
                            Mode.AGGRESSIVE -> R.string.settings_vad_aggressive
                            Mode.VERY_AGGRESSIVE -> R.string.settings_vad_very_aggressive
                            else -> R.string.settings_vad_normal
                        },
                    ),
                    selected = draftVadMode == mode.name,
                    onSelect = { onVadMode(mode.name) },
                    enabled = !running,
                )
            }
        }
        Hint(stringResource(R.string.settings_applies_next_session), Modifier.padding(top = 8.dp))

        SectionTitle(stringResource(R.string.settings_threshold_label), Modifier.padding(top = 20.dp))
        // What the knob is for, in the words someone would use to notice the problem
        // (§29.4 W3). The control itself stays visible (decision 8).
        Hint(stringResource(R.string.settings_threshold_hint), Modifier.padding(top = 2.dp))
        PresetChips(
            selected = GroupPreset.matching(draftKnob),
            onSelect = vm::applyPreset,
            modifier = Modifier.padding(top = 8.dp),
        )
        RotaryKnob(
            value = draftKnob,
            onValueChange = onKnob,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
        )
        Hint(
            stringResource(if (running) R.string.settings_threshold_applies_live else R.string.settings_applies_next_session),
            Modifier.padding(top = 8.dp),
        )

        SectionTitle(stringResource(R.string.settings_remembered_speakers_label), Modifier.padding(top = 24.dp))
        Text(
            stringResource(R.string.settings_remembered_speakers_count, vm.speakers.rememberedCount, SpeakerProfileStore.MAX_PROFILES),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        TextButton(onClick = vm::requestWipeConfirm, modifier = Modifier.padding(top = 4.dp).offset(x = (-12).dp).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.settings_wipe_remembered_speakers))
        }

        // Live, like the knob: someone who turns dimming off mid-session means "stop
        // dimming now", not "stop dimming next time".
        CheckboxRow(stringResource(R.string.settings_dim_toggle), vm.settings.dimWhileRunning, { vm.settings.dimWhileRunning = it }, Modifier.padding(top = 16.dp))
        Hint(stringResource(R.string.settings_dim_hint))
        // "Show loudness" (§34.5) for the mode in force, live like dimming.
        CheckboxRow(stringResource(R.string.settings_show_loudness_toggle), vm.settings.showLoudness(vm.effectiveMode()), vm::setShowLoudness, Modifier.padding(top = 8.dp))
        Hint(stringResource(R.string.settings_show_loudness_hint))
        CheckboxRow(
            stringResource(R.string.settings_chime_toggle),
            vm.settings.chimeAboveLine,
            vm::updateChimeAboveLine,
            Modifier.padding(top = 8.dp).testTag(TestTags.SETTINGS_CHIME),
        )

        // The site and the browser version (§43): the app's only outbound link.
        SectionTitle(stringResource(R.string.settings_website_label), Modifier.padding(top = 24.dp))
        Hint(stringResource(R.string.settings_website_hint), Modifier.padding(top = 2.dp).testTag(TestTags.SETTINGS_WEBSITE_HINT))
        val websiteDescription = stringResource(R.string.settings_open_website_description)
        TextButton(
            onClick = actions.onOpenWebsite,
            modifier = Modifier
                .padding(top = 4.dp)
                .offset(x = (-12).dp)
                .heightIn(min = 48.dp)
                .testTag(TestTags.SETTINGS_WEBSITE)
                .semantics { contentDescription = websiteDescription },
        ) {
            Icon(painterResource(R.drawable.ic_open_in_new_24), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_open_website))
        }
        TextButton(
            onClick = actions.onOpenLicenses,
            modifier = Modifier.padding(top = 16.dp).offset(x = (-12).dp).heightIn(min = 48.dp).testTag(TestTags.SETTINGS_LICENSES),
        ) {
            Text(stringResource(R.string.open_source_licenses))
        }

        // Debug-build-only field-test controls: BuildConfig.DEBUG decides whether the
        // *controls* are shown; BatteryThermalProfiler's per-build-type source sets decide
        // whether logging is structurally possible at all. §29.4 W1.4's capture-source
        // selector must be switchable between sessions without a rebuild.
        if (BuildConfig.DEBUG) {
            CheckboxRow(stringResource(R.string.settings_profiling_toggle), vm.settings.profilingEnabled, { vm.settings.profilingEnabled = it }, Modifier.padding(top = 8.dp))
            Text(stringResource(R.string.settings_audio_source_label), modifier = Modifier.padding(top = 16.dp))
            Column(Modifier.selectableGroup()) {
                AppSettings.SELECTABLE_AUDIO_SOURCES.forEachIndexed { index, source ->
                    RadioRow(
                        text = AppSettings.AUDIO_SOURCE_LABELS[index],
                        selected = vm.settings.audioSource == source,
                        onSelect = { vm.settings.audioSource = source },
                    )
                }
            }
        }
    }
}

/** Tap-to-rename a speaker card (DEVELOPMENT_PLAN.md §11.1) -- in memory for this process --
 * plus the colour choice and the cross-session remember/forget entry point (§11.2). */
@Composable
private fun RenameSpeakerDialog(vm: MainScreenModel, slot: Int) {
    var field by remember(slot) { mutableStateOf(TextFieldValue(vm.renameDraft, TextRange(vm.renameDraft.length))) }
    // Forget clears the draft from outside the field (§11.2); follow it.
    LaunchedEffect(vm.renameDraft) {
        if (vm.renameDraft != field.text) field = TextFieldValue(vm.renameDraft, TextRange(vm.renameDraft.length))
    }
    AlertDialog(
        onDismissRequest = vm::closeRename,
        title = { Text(stringResource(R.string.speaker_rename_title)) },
        text = {
            RenameSpeakerDialogBody(vm, slot, field) {
                field = it
                vm.renameDraft = it.text
            }
        },
        confirmButton = { TextButton(onClick = vm::saveRename, modifier = Modifier.testTag(TestTags.RENAME_SAVE)) { Text(stringResource(R.string.settings_save)) } },
        dismissButton = {
            Row {
                TextButton(onClick = vm::clearRenameName) { Text(stringResource(R.string.speaker_rename_clear)) }
                TextButton(onClick = vm::closeRename) { Text(stringResource(R.string.settings_cancel)) }
            }
        },
    )
}

/** The rename dialog's body: the name field, the colour button, remember/forget. */
@Composable
internal fun RenameSpeakerDialogBody(vm: MainScreenModel, slot: Int, field: TextFieldValue, onFieldChange: (TextFieldValue) -> Unit) {
    val remembered = vm.speakers.profileIdsBySlot.containsKey(slot)
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = field,
            onValueChange = onFieldChange,
            modifier = Modifier.fillMaxWidth().testTag(TestTags.RENAME_FIELD),
            label = { Text(stringResource(R.string.speaker_rename_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false),
            trailingIcon = {
                if (field.text.isNotEmpty()) {
                    IconButton(onClick = { onFieldChange(TextFieldValue("")) }) {
                        Icon(painterResource(R.drawable.ic_close_24), contentDescription = stringResource(R.string.speaker_rename_clear))
                    }
                }
            },
        )
        // The colour swatch is the button's own icon tint -- see it before you tap it.
        TextButton(onClick = vm::openColorPicker, modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp).testTag(TestTags.RENAME_COLOR)) {
            Icon(painterResource(R.drawable.ic_palette_24), contentDescription = null, tint = Color(vm.speakerColor(slot)), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.speaker_color_action))
        }
        // Icon + label text (never icon-only) so its purpose and current state are legible
        // without relying on the fingerprint glyph alone, to people and to TalkBack.
        TextButton(onClick = vm::rememberOrForgetTapped, modifier = Modifier.heightIn(min = 48.dp).testTag(TestTags.RENAME_REMEMBER)) {
            Icon(painterResource(R.drawable.ic_fingerprint_24), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (remembered) R.string.speaker_forget_action else R.string.speaker_remember_action))
        }
    }
}

/** The consent step required before any voice is ever remembered across sessions (§11.2, the
 * owner's explicit design): on-device only, only with the recorded person's consent, auto-deleted
 * after 5 days unseen, and an explicit recommendation against remembering anyone but the phone's
 * own owner or any child. Remember is enabled only once the box is ticked. */
@Composable
private fun RememberSpeakerConsentDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var agreed by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remember_speaker_consent_title, name)) },
        text = { RememberSpeakerConsentBody(name, agreed) { agreed = it } },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = agreed, modifier = Modifier.testTag(TestTags.CONSENT_CONFIRM)) {
                Text(stringResource(R.string.remember_speaker_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** The consent dialog's body, on its own so a screenshot test can render it. */
@Composable
internal fun RememberSpeakerConsentBody(name: String, agreed: Boolean, onAgreedChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.remember_speaker_consent_body, SpeakerProfileStore.RETENTION_DAYS), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.remember_speaker_consent_recommendations),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 16.dp),
        )
        CheckboxRow(
            stringResource(R.string.remember_speaker_consent_checkbox, name),
            agreed,
            onAgreedChange,
            Modifier.padding(top = 16.dp).testTag(TestTags.CONSENT_CHECKBOX),
        )
    }
}
