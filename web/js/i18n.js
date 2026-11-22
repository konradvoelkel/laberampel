// Every user-visible string, in English and German. Wording is the Android app's
// (app/src/main/res/values/strings.xml and values-de/strings.xml, 2026-09-20) wherever the same
// screen exists; keys keep the Android names so the two can be diffed. Web-only strings (browser
// microphone, big-screen view, offline) are marked with a `web_` prefix. A key missing in German
// falls back to English, like Android's resource fallback -- keep the two blocks in step.
//
// Placeholders follow Android: %1$s, %1$d. Plurals are two keys: <key>_one, <key>_other.

const EN = {
  app_name: 'Laberampel',
  record: 'Start',
  stop: 'Stop',
  status_stopped: 'Not listening',
  status_listening: 'Listening',
  listening_indicator_speech: 'Someone is speaking',
  listening_indicator_silence: 'Quiet right now',
  elapsed_caption_running: 'session time',
  elapsed_caption_summary: 'session time · %1$s of it was speech',
  status_mic_silenced: "Can't hear anything — another app or a call is using the microphone.",
  status_mic_failed: 'The microphone stopped working. Tap Start to try again.',
  setup_headline: "Who's in the conversation?",
  setup_hint: 'How many people, including you? A rough guess is fine.',
  speaker_count_chip_description: '%1$d people',
  new_session: 'New session',
  speaker_row_format: 'Speaker %1$d',
  speaker_row_detail_format: '%1$s · %2$d%%',
  speaker_row_might_be_two_people: 'Might be two people. If so, turn “Telling voices apart” up in Settings.',
  speaker_empty_state: 'Nobody has spoken yet.',
  speaker_warming_up: 'Learning voices…',
  speaker_summary_label: 'Session summary',
  speaker_limit_reached_hint: 'Following the most voices this app can — %1$d. Anyone new is counted with whoever they sound closest to.',
  speaker_more_than_expected_hint: "Heard more voices than you estimated. That's fine — the estimate is only a starting point.",
  privacy_note: 'Processed on this device only. Nothing is recorded, saved, or sent anywhere.',
  settings: 'Settings',
  for_the_room_title: 'For the room',
  for_the_room_headline: 'For everyone in the room',
  for_the_room_what: 'This computer is measuring how much each person speaks, so the group can see whether the conversation is balanced. It listens through the microphone while a session is running and shows one bar per voice.',
  for_the_room_not_recorded: 'Nothing is recorded. No audio is saved, and nothing is sent anywhere — this page makes no network connections while it runs.',
  for_the_room_no_identity: 'It does not know who you are. It only tells voices apart; any names on the screen were typed in by the person running it.',
  for_the_room_rough: 'It is rough. Two similar voices can be counted as one, and quiet voices can be missed. Treat it as a mirror for the group, not a measurement of anyone.',
  for_the_room_opt_out: 'If you would rather not be part of this, say so. The person running it can stop at any time, and everything on the screen disappears when the page is closed.',
  settings_vad_sensitivity_label: 'Background noise',
  settings_vad_normal: 'Normal room (recommended)',
  settings_vad_aggressive: 'Noisy room — ignore more background sound',
  settings_vad_very_aggressive: 'Very noisy room — quiet voices may be missed',
  settings_threshold_label: 'Telling voices apart',
  settings_applies_next_session: 'Changes apply the next time you start a session.',
  settings_threshold_applies_live: 'Applies immediately to the running session.',
  settings_threshold_hint: 'Turn up if two people are being counted as one. Turn down if one person is being counted as two.',
  rotary_knob_value_description: 'Telling voices apart, %1$d percent',
  settings_save: 'Save',
  settings_cancel: 'Cancel',
  settings_reset: 'Reset to defaults',
  speaker_rename_title: 'Rename speaker',
  speaker_rename_hint: 'Name',
  speaker_rename_content_description: 'Rename %1$s',
  speaker_rename_clear: 'Clear name',
  speaker_color_action: 'Speaker color',
  speaker_color_picker_title: 'Pick a color for %1$s',
  ok: 'OK',
  settings_dim_toggle: 'Dim the screen after a few minutes',
  settings_dim_hint: 'The percentages stay readable. Tap or press a key to bring the brightness back.',
  navigate_up: 'Back',
  // §34.2 modes
  setup_mode_label: 'What should it measure?',
  mode_voices: 'Voices',
  mode_adults_vs_children: 'Adults vs children',
  mode_level_only: 'Level only',
  mode_voices_description: 'One bar per voice: who spoke how long, and how often.',
  mode_adults_vs_children_description: 'Two bars, adults and children. Nobody is told apart individually.',
  mode_level_only_description: 'Only how loud the room is. No voices are told apart at all.',
  mode_adults_vs_children_unavailable: 'Adults vs children is not available: the classifier file is missing (classifier not available).',
  class_adults: 'Adults',
  class_children: 'Children',
  // §34.3 presets
  setup_preset_label: "Who's talking?",
  preset_adults: 'Adults',
  preset_mixed: 'Mixed',
  preset_children: 'Children',
  preset_custom: 'Custom',
  preset_custom_hint: 'Set by hand under Settings › Telling voices apart.',
  // §34.4 enrolment
  enrolment_label: 'Say your name (optional)',
  enrolment_hint: 'Tap the microphone and let each person talk for a few seconds. It helps keep the right name on the right voice. Nothing is saved — it is gone when the page closes.',
  enrolment_name_hint: 'Name',
  enrolment_record_description: 'Record the voice of %1$s',
  enrolment_redo_description: 'Voice of %1$s recorded. Tap to record again.',
  enrolment_clear_description: 'Clear %1$s',
  enrolment_recording: 'Listening… keep talking',
  enrolment_done: 'Got it',
  enrolment_failed: "Didn't hear enough. Try again a little closer to the microphone.",
  enrolment_permission_needed: 'The microphone is needed to record a voice.',
  // §34.5 turns and loudness
  speaker_row_turns_one: '%1$d turn · longest %2$s',
  speaker_row_turns_other: '%1$d turns · longest %2$s',
  speaker_row_quiet_hint: "Hasn't had a turn in a while.",
  speaker_row_louder_format: 'Louder than the group by %1$d dB',
  speaker_row_quieter_format: 'Quieter than the group by %1$d dB',
  settings_show_loudness_toggle: 'Show loudness',
  settings_show_loudness_hint: 'A hint about who might be drowning whom out, not a measurement — microphones adjust their own gain.',
  settings_chime_toggle: 'Chime when the room gets too loud (Level only)',
  level_setup_hint: 'It shows how loud the room is. While it runs, tap “This is too loud” when the room is at the level you don\'t want.',
  level_band_below: 'Fine',
  level_band_near: 'Getting loud',
  level_band_above: 'Too loud',
  level_meter_description: 'Room level: %1$s',
  level_too_loud_button: 'This is too loud',
  level_too_loud_set: 'The line is now at how loud the room is right now.',
  elapsed_caption_level_summary: 'session time · %1$d%% of it above the line',
  settings_level_line_label: '“Too loud” line',
  // §34.7 table view, rationale
  action_table_view: 'Table view',
  action_list_view: 'List view',
  ring_description_item: '%1$s: %2$d percent, %3$d turns',
  ring_description_empty: 'Nobody has spoken yet.',
  rationale_title: 'Why share and turns?',
  speaker_color_names: ['Orange', 'Sky blue', 'Green', 'Yellow', 'Blue', 'Vermilion', 'Pink', 'Grey', 'Deep indigo', 'Indigo', 'Light indigo', 'Grey violet'],
  // web only
  web_microphone_label: 'Microphone',
  web_microphone_default: 'Default microphone',
  web_microphone_note: 'Laptop microphones are poor at a table: they hear the nearest person and lose the rest. A USB or Bluetooth conference microphone in the middle of the table helps a lot.',
  web_microphone_permission: 'Allow the microphone to see its name and to start.',
  web_microphone_denied: 'Microphone access was refused. Allow it in the browser\'s site settings and reload.',
  web_microphone_unavailable: 'No microphone could be opened.',
  web_big_screen: 'Big screen (F)',
  web_big_screen_hint: 'Press F or Esc to leave the big-screen view.',
  web_language: 'Language',
  web_loading_models: 'Loading the voice models… (once; they are kept for offline use)',
  web_loading_failed: 'The voice models could not be loaded. Run scripts/fetch_vendored_deps.sh and serve the folder over http(s).',
  web_not_secure: 'The microphone only works over https:// or on localhost.',
  web_offline_ready: 'Ready for offline use.',
  web_resampled: 'Microphone at %1$d Hz, resampled to 16 kHz in the browser.',
  web_overloaded: 'This computer is falling behind the microphone; results may be rough.',
  web_privacy_title: 'Privacy',
  web_no_network: 'This page makes no network connections while it runs and stores no audio.',
  web_pipeline_busy: 'Working…',
  web_close: 'Close',
  web_summary_speech_total: 'Speech total',
  web_turns_short: 'turns',
  web_privacy_policy_link: 'Privacy policy',
  web_skip_to_content: 'Skip to content',
  web_session_running_title: 'Session in progress',
  web_announce_new_voice: 'New voice: %1$s',
  web_no_sound_yet: "No sound heard yet — check that the right microphone is selected and that someone is talking.",
  web_replay_notice: 'Test mode (?replay=1): playing a recorded fixture, not the microphone. Not for real use.',
  web_replay_fixture_label: 'Test fixture (not a real microphone)',
};

const DE = {
  app_name: 'Laberampel',
  record: 'Start',
  stop: 'Stopp',
  status_stopped: 'Hört nicht zu',
  status_listening: 'Hört zu',
  listening_indicator_speech: 'Gerade spricht jemand',
  listening_indicator_silence: 'Gerade still',
  elapsed_caption_running: 'Sitzungsdauer',
  elapsed_caption_summary: 'Sitzungsdauer · davon %1$s gesprochen',
  status_mic_silenced: 'Kein Ton — eine andere App oder ein Anruf benutzt das Mikrofon.',
  status_mic_failed: 'Das Mikrofon funktioniert nicht mehr. Tippe auf Start, um es noch einmal zu versuchen.',
  setup_headline: 'Wer redet mit?',
  setup_hint: 'Wie viele Personen, dich eingeschlossen? Eine grobe Schätzung reicht.',
  speaker_count_chip_description: '%1$d Personen',
  new_session: 'Neue Sitzung',
  speaker_row_format: 'Stimme %1$d',
  speaker_row_detail_format: '%1$s · %2$d %%',
  speaker_row_might_be_two_people: 'Vielleicht zwei Personen. Falls ja, in den Einstellungen „Stimmen unterscheiden“ höher drehen.',
  speaker_empty_state: 'Noch hat niemand gesprochen.',
  speaker_warming_up: 'Stimmen werden gelernt …',
  speaker_summary_label: 'Zusammenfassung',
  speaker_limit_reached_hint: 'Mehr als %1$d Stimmen kann die App nicht auseinanderhalten. Wer neu dazukommt, wird der ähnlichsten Stimme zugerechnet.',
  speaker_more_than_expected_hint: 'Es wurden mehr Stimmen gehört als geschätzt. Das ist in Ordnung — die Schätzung ist nur ein Startwert.',
  privacy_note: 'Alles bleibt auf diesem Gerät. Nichts wird aufgenommen, gespeichert oder verschickt.',
  settings: 'Einstellungen',
  for_the_room_title: 'Für alle im Raum',
  for_the_room_headline: 'Für alle im Raum',
  for_the_room_what: 'Dieser Computer misst, wie viel jede Person redet, damit die Gruppe sehen kann, ob das Gespräch ausgewogen ist. Solange eine Sitzung läuft, hört er über das Mikrofon zu und zeigt pro Stimme einen Balken.',
  for_the_room_not_recorded: 'Nichts wird aufgenommen. Es wird kein Ton gespeichert und nichts verschickt — diese Seite baut während der Sitzung keine Netzwerkverbindung auf.',
  for_the_room_no_identity: 'Es weiß nicht, wer du bist. Es unterscheidet nur Stimmen; Namen auf dem Bildschirm hat die Person eingetippt, die es bedient.',
  for_the_room_rough: 'Es ist ungenau. Zwei ähnliche Stimmen können als eine gezählt werden, leise Stimmen können untergehen. Es ist ein Spiegel für die Gruppe, keine Messung einzelner Personen.',
  for_the_room_opt_out: 'Wer nicht dabei sein möchte, sagt es einfach. Die Person am Gerät kann jederzeit stoppen, und beim Schließen der Seite verschwindet alles, was auf dem Bildschirm war.',
  settings_vad_sensitivity_label: 'Hintergrundgeräusche',
  settings_vad_normal: 'Normaler Raum (empfohlen)',
  settings_vad_aggressive: 'Lauter Raum — mehr Hintergrundgeräusche ausblenden',
  settings_vad_very_aggressive: 'Sehr lauter Raum — leise Stimmen können untergehen',
  settings_threshold_label: 'Stimmen unterscheiden',
  settings_applies_next_session: 'Gilt ab der nächsten Sitzung.',
  settings_threshold_applies_live: 'Gilt sofort für die laufende Sitzung.',
  settings_threshold_hint: 'Höher drehen, wenn zwei Personen als eine gezählt werden. Niedriger drehen, wenn eine Person als zwei gezählt wird.',
  rotary_knob_value_description: 'Stimmen unterscheiden, %1$d Prozent',
  settings_save: 'Speichern',
  settings_cancel: 'Abbrechen',
  settings_reset: 'Zurücksetzen',
  speaker_rename_title: 'Stimme benennen',
  speaker_rename_hint: 'Name',
  speaker_rename_content_description: '%1$s umbenennen',
  speaker_rename_clear: 'Namen löschen',
  speaker_color_action: 'Farbe',
  speaker_color_picker_title: 'Farbe für %1$s wählen',
  ok: 'OK',
  settings_dim_toggle: 'Bildschirm nach ein paar Minuten abdunkeln',
  settings_dim_hint: 'Die Prozentzahlen bleiben lesbar. Einmal tippen oder eine Taste drücken, und der Bildschirm wird wieder hell.',
  navigate_up: 'Zurück',
  setup_mode_label: 'Was soll gemessen werden?',
  mode_voices: 'Stimmen',
  mode_adults_vs_children: 'Erwachsene vs. Kinder',
  mode_level_only: 'Nur Lautstärke',
  mode_voices_description: 'Ein Balken pro Stimme: wer wie lange und wie oft gesprochen hat.',
  mode_adults_vs_children_description: 'Zwei Balken, Erwachsene und Kinder. Niemand wird einzeln unterschieden.',
  mode_level_only_description: 'Nur, wie laut es im Raum ist. Stimmen werden gar nicht unterschieden.',
  mode_adults_vs_children_unavailable: '„Erwachsene vs. Kinder“ ist nicht verfügbar: die Klassifikator-Datei fehlt.',
  class_adults: 'Erwachsene',
  class_children: 'Kinder',
  setup_preset_label: 'Wer redet?',
  preset_adults: 'Erwachsene',
  preset_mixed: 'Gemischt',
  preset_children: 'Kinder',
  preset_custom: 'Eigene',
  preset_custom_hint: 'Von Hand eingestellt unter Einstellungen › Stimmen unterscheiden.',
  enrolment_label: 'Sag deinen Namen (optional)',
  enrolment_hint: 'Tippe auf das Mikrofon und lass jede Person ein paar Sekunden reden. So bleibt der richtige Name eher bei der richtigen Stimme. Nichts wird gespeichert — beim Schließen der Seite ist es weg.',
  enrolment_name_hint: 'Name',
  enrolment_record_description: 'Stimme von %1$s aufnehmen',
  enrolment_redo_description: 'Stimme von %1$s aufgenommen. Tippen, um es zu wiederholen.',
  enrolment_clear_description: '%1$s löschen',
  enrolment_recording: 'Hört zu … weiterreden',
  enrolment_done: 'Passt',
  enrolment_failed: 'Zu wenig gehört. Versuch es noch einmal, etwas näher am Mikrofon.',
  enrolment_permission_needed: 'Zum Aufnehmen einer Stimme wird das Mikrofon gebraucht.',
  speaker_row_turns_one: '%1$d Redebeitrag · längster %2$s',
  speaker_row_turns_other: '%1$d Redebeiträge · längster %2$s',
  speaker_row_quiet_hint: 'Schon eine Weile nicht mehr zu Wort gekommen.',
  speaker_row_louder_format: 'Um %1$d dB lauter als die Gruppe',
  speaker_row_quieter_format: 'Um %1$d dB leiser als die Gruppe',
  settings_show_loudness_toggle: 'Lautstärke anzeigen',
  settings_show_loudness_hint: 'Ein Hinweis, wer wen übertönen könnte, keine Messung — Mikrofone regeln sich selbst nach.',
  settings_chime_toggle: 'Ton, wenn es im Raum zu laut wird (nur bei „Nur Lautstärke“)',
  level_setup_hint: 'Es zeigt, wie laut es im Raum ist. Tippe während der Sitzung auf „Das ist zu laut“, wenn der Raum so laut ist, wie du es nicht möchtest.',
  level_band_below: 'In Ordnung',
  level_band_near: 'Wird laut',
  level_band_above: 'Zu laut',
  level_meter_description: 'Lautstärke im Raum: %1$s',
  level_too_loud_button: 'Das ist zu laut',
  level_too_loud_set: 'Die Linie liegt jetzt bei der aktuellen Lautstärke.',
  elapsed_caption_level_summary: 'Sitzungsdauer · davon %1$d %% über der Linie',
  settings_level_line_label: 'Linie „zu laut“',
  action_table_view: 'Tischansicht',
  action_list_view: 'Listenansicht',
  ring_description_item: '%1$s: %2$d Prozent, %3$d Redebeiträge',
  ring_description_empty: 'Noch hat niemand gesprochen.',
  rationale_title: 'Warum Anteil und Redebeiträge?',
  speaker_color_names: ['Orange', 'Himmelblau', 'Grün', 'Gelb', 'Blau', 'Zinnoberrot', 'Rosa', 'Grau', 'Dunkles Indigo', 'Indigo', 'Helles Indigo', 'Grauviolett'],
  web_microphone_label: 'Mikrofon',
  web_microphone_default: 'Standard-Mikrofon',
  web_microphone_note: 'Laptop-Mikrofone taugen am Tisch wenig: sie hören die nächste Person und verlieren den Rest. Ein USB- oder Bluetooth-Konferenzmikrofon in der Tischmitte hilft sehr.',
  web_microphone_permission: 'Erlaube das Mikrofon, um seinen Namen zu sehen und zu starten.',
  web_microphone_denied: 'Der Zugriff auf das Mikrofon wurde abgelehnt. Erlaube ihn in den Website-Einstellungen des Browsers und lade die Seite neu.',
  web_microphone_unavailable: 'Es konnte kein Mikrofon geöffnet werden.',
  web_big_screen: 'Großbild (F)',
  web_big_screen_hint: 'F oder Esc drücken, um das Großbild zu verlassen.',
  web_language: 'Sprache',
  web_loading_models: 'Stimm-Modelle werden geladen … (einmalig; sie bleiben für die Offline-Nutzung)',
  web_loading_failed: 'Die Stimm-Modelle konnten nicht geladen werden. scripts/fetch_vendored_deps.sh ausführen und den Ordner über http(s) bereitstellen.',
  web_not_secure: 'Das Mikrofon funktioniert nur über https:// oder auf localhost.',
  web_offline_ready: 'Bereit für die Offline-Nutzung.',
  web_resampled: 'Mikrofon mit %1$d Hz, im Browser auf 16 kHz umgerechnet.',
  web_overloaded: 'Dieser Computer kommt dem Mikrofon nicht hinterher; die Ergebnisse können ungenau sein.',
  web_privacy_title: 'Datenschutz',
  web_no_network: 'Diese Seite baut während der Sitzung keine Netzwerkverbindung auf und speichert keinen Ton.',
  web_pipeline_busy: 'Arbeitet …',
  web_close: 'Schließen',
  web_summary_speech_total: 'Gesprochen insgesamt',
  web_turns_short: 'Redebeiträge',
  web_privacy_policy_link: 'Datenschutz',
  web_skip_to_content: 'Zum Inhalt springen',
  web_session_running_title: 'Sitzung läuft',
  web_announce_new_voice: 'Neue Stimme: %1$s',
  web_no_sound_yet: 'Noch kein Ton gehört — prüfe, ob das richtige Mikrofon ausgewählt ist und ob jemand spricht.',
  web_replay_notice: 'Testmodus (?replay=1): Eine aufgezeichnete Testdatei wird abgespielt, nicht das Mikrofon. Nicht für den echten Gebrauch.',
  web_replay_fixture_label: 'Testdatei (kein echtes Mikrofon)',
};

export const LANGUAGES = Object.freeze({ en: EN, de: DE });

export function detectLanguage() {
  try {
    const param = new URLSearchParams(globalThis.location?.search ?? '').get('lang');
    if (param && param in LANGUAGES) return param;
  } catch { /* no location (node) */ }
  const nav = (globalThis.navigator?.language ?? 'en').toLowerCase();
  return nav.startsWith('de') ? 'de' : 'en';
}

let current = 'en';

export function setLanguage(lang) {
  current = lang in LANGUAGES ? lang : 'en';
  if (globalThis.document) document.documentElement.lang = current;
  return current;
}

export function currentLanguage() {
  return current;
}

/** Fills %1$s / %1$d / %2$s placeholders and unescapes %% like Android's formatter. */
export function format(template, ...args) {
  return String(template)
    .replace(/%(\d+)\$[sd]/g, (_, n) => String(args[Number(n) - 1] ?? ''))
    .replace(/%%/g, '%');
}

export function t(key, ...args) {
  const table = LANGUAGES[current];
  const value = key in table ? table[key] : (key in EN ? EN[key] : key);
  return typeof value === 'string' ? format(value, ...args) : value;
}

/** Android-style plural: `key_one` when n === 1, else `key_other`. */
export function plural(key, n, ...args) {
  return t(n === 1 ? `${key}_one` : `${key}_other`, n, ...args);
}

/** Android's formatDuration: m:ss (minutes may exceed 59). */
export function formatDuration(ms) {
  const totalSeconds = Math.floor(Math.max(0, ms) / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = totalSeconds % 60;
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

/** Applies data-i18n="key" (textContent) and data-i18n-attr="attr:key;attr2:key2" to a subtree. */
export function applyTranslations(root = document) {
  for (const el of root.querySelectorAll('[data-i18n]')) el.textContent = t(el.dataset.i18n);
  for (const el of root.querySelectorAll('[data-i18n-attr]')) {
    for (const pair of el.dataset.i18nAttr.split(';')) {
      const [attr, key] = pair.split(':').map((s) => s.trim());
      if (attr && key) el.setAttribute(attr, t(key));
    }
  }
}
