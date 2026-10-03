// The browser app's controller: the web counterpart of MainActivity (before / during / after
// screens, rename dialog with the in-house colour picker, settings, table view, big-screen view)
// wired to the pipeline worker (the counterpart of AudioCaptureService). Names, colours and
// enrolment seeds live in this module's memory only; the only persistence is settings.js.
import { t, plural, formatDuration, applyTranslations, detectLanguage, setLanguage, currentLanguage } from '../i18n.js';
import { settings } from '../settings.js';
import { SessionMode, GroupPreset, GROUP_PRESET_THRESHOLD, thresholdFor, matchingPreset, usesEmbedder } from '../pipeline/session_mode.js';
import { PALETTE, colourForSlot, contrastingInk, LEVEL_BAND_COLOURS, CLASS_COLOURS } from './colours.js';
import { drawRing } from './ring.js';
import { Capture, listMicrophones } from '../audio/capture.js';
import { ReplayCapture } from '../audio/replay_capture.js';
import { SHOW_ABOVE_DB, MIN_LINE_DB, MAX_LINE_DB, SILENCE_DBFS } from '../pipeline/loudness.js';
import { SLOT_ADULTS, SLOT_CHILDREN } from '../pipeline/adult_child.js';
import { DEFAULT_HARD_MAX_SPEAKERS } from '../pipeline/online_clusterer.js';

// MainActivity's constants: the display cutoff equals the eviction cutoff by construction (§25).
const MIN_DISPLAYED_DURATION_MS = 2000;
const DIM_AFTER_MS = 3 * 60 * 1000;
const MIN_SPEAKER_COUNT = 2;
const MAX_SPEAKER_COUNT = 8;
const DEFAULT_EXPECTED_SPEAKERS = 3;

const $ = (id) => document.getElementById(id);

// ?replay=1 drives the app from a recorded fixture instead of the microphone (see
// js/audio/replay_capture.js) -- for manual testing, demos, or a browser-automation UX run with
// no real mic available. Never set by the app itself; a tester opts in via the URL.
const REPLAY_MODE = new URLSearchParams(location.search).get('replay') === '1';

const state = {
  phase: 'setup', // setup | running | summary
  expectedSpeakers: DEFAULT_EXPECTED_SPEAKERS,
  mode: settings.sessionMode,
  preset: settings.groupPreset,
  names: new Map(), // tile -> name
  colours: new Map(), // tile -> hex
  seeds: new Map(), // tile -> Float32Array (RAM only)
  slotToTile: [], // slot -> tile for the current session
  enrolling: null, // tile being recorded
  micDeviceId: null,
  workerReady: false,
  embedderLoaded: false,
  classifierAvailable: false,
  last: null, // last worker state
  lastAt: 0,
  everHeardSpeech: false, // true once the VAD has seen speech at least once this session
  tableView: false,
  bigscreen: false,
  dimTimer: null,
  rows: new Map(), // slot -> row element
  renameSlot: null,
  renameColour: null,
};

const worker = new Worker(new URL('../audio/pipeline_worker.js', import.meta.url), { type: 'module' });
const workletUrl = new URL('../audio/capture_worklet.js', import.meta.url).href;
const capture = REPLAY_MODE ? new ReplayCapture(workletUrl) : new Capture(workletUrl);

// ------------------------------------------------------------------------------ language
function initLanguage() {
  const lang = setLanguage(detectLanguage());
  $('langSelect').value = lang;
  $('langSelect').addEventListener('change', () => {
    setLanguage($('langSelect').value);
    const url = new URL(location.href);
    url.searchParams.set('lang', currentLanguage());
    history.replaceState(null, '', url);
    $('linkRationale').href = currentLanguage() === 'de' ? 'rationale/de.html' : 'rationale/index.html';
    $('linkForTheRoom').href = `for-the-room.html?lang=${currentLanguage()}`;
    retranslate();
  });
  $('linkRationale').href = lang === 'de' ? 'rationale/de.html' : 'rationale/index.html';
  $('linkForTheRoom').href = `for-the-room.html?lang=${lang}`;
}

function retranslate() {
  applyTranslations(document);
  document.title = t('app_name');
  renderSetup();
  renderStatus();
  renderSession();
  $('btnTableView').textContent = state.tableView ? t('action_list_view') : t('action_table_view');
  $('btnBigScreen').textContent = t('web_big_screen');
}

// ------------------------------------------------------------------------------ setup screen
function chip(label, checked, onSelect, { disabled = false, describedBy = null, role = 'radio' } = {}) {
  const b = document.createElement('button');
  b.type = 'button';
  b.className = 'chip';
  b.setAttribute('role', role);
  b.setAttribute('aria-checked', String(checked));
  b.textContent = label;
  b.disabled = disabled;
  if (describedBy) b.setAttribute('aria-label', describedBy);
  b.addEventListener('click', onSelect);
  return b;
}

function renderSetup() {
  // count chips 2-8
  const counts = $('countChips');
  counts.replaceChildren();
  for (let n = MIN_SPEAKER_COUNT; n <= MAX_SPEAKER_COUNT; n++) {
    counts.append(chip(String(n), n === state.expectedSpeakers, () => { state.expectedSpeakers = n; renderSetup(); }, { describedBy: t('speaker_count_chip_description', n) }));
  }
  counts.hidden = state.mode !== SessionMode.VOICES;
  $('countLabel').hidden = counts.hidden;
  // The headline asks for a head count, which only the Voices mode uses.
  $('setupHeadline').hidden = counts.hidden;
  $('setupHint').hidden = counts.hidden;

  // modes
  const modes = $('modeChips');
  modes.replaceChildren();
  const modeDefs = [
    [SessionMode.VOICES, 'mode_voices', 'mode_voices_description', false],
    [SessionMode.ADULTS_VS_CHILDREN, 'mode_adults_vs_children', 'mode_adults_vs_children_description', !state.classifierAvailable],
    [SessionMode.LEVEL_ONLY, 'mode_level_only', 'mode_level_only_description', false],
  ];
  for (const [mode, key, , disabled] of modeDefs) {
    modes.append(chip(t(key), mode === state.mode, () => { setMode(mode); }, { disabled }));
  }
  const def = modeDefs.find(([m]) => m === state.mode);
  $('modeDescription').textContent = t(def[2]) + (state.mode === SessionMode.ADULTS_VS_CHILDREN && !state.classifierAvailable ? ' ' + t('mode_adults_vs_children_unavailable') : '');
  if (!state.classifierAvailable && state.workerReady) {
    const unavailable = document.createElement('div');
    unavailable.className = 'hint';
    unavailable.textContent = t('mode_adults_vs_children_unavailable');
    $('modeDescription').append(document.createElement('br'), unavailable);
  }

  // presets
  const presets = $('presetChips');
  presets.replaceChildren();
  for (const [preset, key] of [[GroupPreset.ADULTS, 'preset_adults'], [GroupPreset.MIXED, 'preset_mixed'], [GroupPreset.CHILDREN, 'preset_children'], [GroupPreset.CUSTOM, 'preset_custom']]) {
    presets.append(chip(t(key), preset === state.preset, () => { setPreset(preset); }));
  }
  $('presetHint').hidden = state.preset !== GroupPreset.CUSTOM;
  $('presetBlock').hidden = state.mode !== SessionMode.VOICES;

  // enrolment tiles
  $('enrolBlock').hidden = state.mode !== SessionMode.VOICES;
  renderTiles();

  $('levelSetupHint').hidden = state.mode !== SessionMode.LEVEL_ONLY;
  $('btnStart').disabled = !state.workerReady || (usesEmbedder(state.mode) && !state.embedderLoaded);
}

function setMode(mode) {
  state.mode = mode;
  settings.sessionMode = mode;
  if (usesEmbedder(mode) && !state.embedderLoaded) {
    state.workerReady = false;
    showLoadNotice(t('web_loading_models'));
    worker.postMessage({ type: 'init', mode, vadMode: settings.vadMode });
  }
  renderSetup();
}

function setPreset(preset) {
  state.preset = preset;
  settings.groupPreset = preset;
  if (GROUP_PRESET_THRESHOLD[preset] !== null) {
    settings.clusteringThreshold = GROUP_PRESET_THRESHOLD[preset];
    worker.postMessage({ type: 'setThreshold', value: settings.clusteringThreshold });
  }
  renderSetup();
}

function tileColour(tile) {
  return state.colours.get(tile) ?? colourForSlot(tile);
}

function tileName(tile) {
  return state.names.get(tile) || t('speaker_row_format', tile + 1);
}

function renderTiles() {
  const tiles = $('enrolTiles');
  tiles.replaceChildren();
  for (let tile = 0; tile < state.expectedSpeakers; tile++) {
    const el = document.createElement('div');
    el.className = 'tile';
    el.style.setProperty('--c', tileColour(tile));
    const swatch = document.createElement('span');
    swatch.className = 'swatch';
    swatch.setAttribute('role', 'img');
    swatch.setAttribute('aria-label', t('speaker_color_names')[PALETTE.indexOf(tileColour(tile))] ?? '');
    const input = document.createElement('input');
    input.type = 'text';
    input.maxLength = 40;
    input.placeholder = t('enrolment_name_hint');
    input.setAttribute('aria-label', `${t('enrolment_name_hint')} ${tile + 1}`);
    input.value = state.names.get(tile) ?? '';
    input.addEventListener('input', () => { state.names.set(tile, input.value.trim()); });
    const mic = document.createElement('button');
    mic.type = 'button';
    mic.className = 'mic';
    const has = state.seeds.has(tile);
    const recording = state.enrolling === tile;
    mic.classList.toggle('done', has && !recording);
    mic.classList.toggle('recording', recording);
    mic.textContent = recording ? '●' : has ? '✓' : '🎤';
    mic.setAttribute('aria-label', has ? t('enrolment_redo_description', tileName(tile)) : t('enrolment_record_description', tileName(tile)));
    mic.addEventListener('click', () => enrol(tile));
    const clear = document.createElement('button');
    clear.type = 'button';
    clear.className = 'clear';
    clear.textContent = '×';
    clear.setAttribute('aria-label', t('enrolment_clear_description', tileName(tile)));
    clear.addEventListener('click', () => { state.seeds.delete(tile); state.names.delete(tile); renderTiles(); });
    const status = document.createElement('div');
    status.className = 'tile-status';
    status.dataset.tile = String(tile);
    status.textContent = recording ? t('enrolment_recording') : has ? t('enrolment_done') : '';
    el.append(swatch, input, mic, clear, status);
    tiles.append(el);
  }
}

function tileStatus(tile, text) {
  const el = $('enrolTiles').querySelector(`.tile-status[data-tile="${tile}"]`);
  if (el) el.textContent = text;
}

async function enrol(tile) {
  if (state.enrolling !== null || state.phase === 'running') return;
  try {
    await ensureCapture();
  } catch (e) {
    tileStatus(tile, micErrorText(e));
    return;
  }
  state.enrolling = tile;
  renderTiles();
  worker.postMessage({ type: 'enrol', tile });
}

// ------------------------------------------------------------------------------ microphone
function micErrorText(e) {
  if (e?.name === 'NotAllowedError' || e?.name === 'SecurityError') return t('web_microphone_denied');
  return t('web_microphone_unavailable');
}

async function refreshMicrophones() {
  const select = $('micSelect');
  if (REPLAY_MODE) {
    select.replaceChildren();
    const o = document.createElement('option');
    o.value = '';
    o.textContent = t('web_replay_fixture_label');
    select.append(o);
    select.disabled = true;
    $('micStatus').textContent = '';
    return;
  }
  const devices = await listMicrophones().catch(() => []);
  select.replaceChildren();
  const def = document.createElement('option');
  def.value = '';
  def.textContent = t('web_microphone_default');
  select.append(def);
  devices.forEach((d, i) => {
    if (!d.deviceId || d.deviceId === 'default') return;
    const o = document.createElement('option');
    o.value = d.deviceId;
    o.textContent = d.label || `${t('web_microphone_label')} ${i + 1}`;
    select.append(o);
  });
  select.value = state.micDeviceId ?? '';
  if (select.value !== (state.micDeviceId ?? '')) { state.micDeviceId = null; select.value = ''; }
  const anyLabel = devices.some((d) => d.label);
  $('micStatus').textContent = !isSecureContext ? t('web_not_secure') : anyLabel ? '' : t('web_microphone_permission');
}

async function ensureCapture() {
  if (capture.running) return;
  const port = await capture.start(state.micDeviceId);
  worker.postMessage({ type: 'audioPort', port }, [port]);
  await refreshMicrophones();
  if (capture.sampleRate && capture.sampleRate !== 16000) $('micStatus').textContent = t('web_resampled', capture.sampleRate);
}

// ------------------------------------------------------------------------------ session
async function startSession() {
  try {
    await ensureCapture();
  } catch (e) {
    $('micStatus').textContent = micErrorText(e);
    return;
  }
  // Slots 0..k-1 are the enrolled tiles in tile order (§34.4), the remaining tiles follow, so a
  // name typed into a tile lands on the slot that tile seeds.
  const tiles = Array.from({ length: state.expectedSpeakers }, (_, i) => i);
  const seeded = tiles.filter((i) => state.seeds.has(i));
  const unseeded = tiles.filter((i) => !state.seeds.has(i));
  state.slotToTile = state.mode === SessionMode.VOICES ? [...seeded, ...unseeded] : [];
  const seeds = seeded.map((i) => state.seeds.get(i));
  state.rows.clear();
  $('listView').replaceChildren();
  $('sessionNotice').hidden = true;
  $('levelNote').textContent = '';
  worker.postMessage({
    type: 'start',
    mode: state.mode,
    expectedSpeakers: state.expectedSpeakers,
    threshold: thresholdFor(state.preset, settings.clusteringThreshold),
    vadMode: settings.vadMode,
    seeds,
    lineDb: settings.tooLoudLineDb,
    chime: settings.chimeAboveLine,
  });
  state.phase = 'running';
  state.last = null;
  state.everHeardSpeech = false;
  showView();
  armDimming();
}

async function stopSession() {
  worker.postMessage({ type: 'stop' });
  await capture.stop();
  state.phase = 'summary';
  disarmDimming();
  showView();
}

function newSession() {
  state.phase = 'setup';
  state.last = null;
  showView();
  renderSetup();
  refreshMicrophones();
}

function showView() {
  const running = state.phase === 'running';
  const inSession = state.phase !== 'setup';
  $('viewSetup').hidden = inSession;
  $('viewSession').hidden = !inSession;
  $('btnStop').hidden = !running;
  $('btnNewSession').hidden = state.phase !== 'summary';
  $('summaryLabel').hidden = state.phase !== 'summary';
  $('btnTableView').hidden = !inSession || state.mode === SessionMode.LEVEL_ONLY;
  $('btnBigScreen').hidden = !inSession;
  $('listView').hidden = !inSession || state.mode === SessionMode.LEVEL_ONLY || state.tableView;
  $('ringView').hidden = !inSession || state.mode === SessionMode.LEVEL_ONLY || !state.tableView;
  $('levelView').hidden = !inSession || state.mode !== SessionMode.LEVEL_ONLY;
  $('btnTooLoud').disabled = !running;
  renderStatus();
  renderSession();
}

// ------------------------------------------------------------------------------ rendering
function slotName(slot) {
  if (state.mode === SessionMode.ADULTS_VS_CHILDREN) return slot === SLOT_CHILDREN ? t('class_children') : t('class_adults');
  const tile = state.slotToTile[slot] ?? slot;
  return state.names.get(tile) || t('speaker_row_format', slot + 1);
}

function slotColour(slot) {
  if (state.mode === SessionMode.ADULTS_VS_CHILDREN) return CLASS_COLOURS[slot] ?? colourForSlot(slot);
  const tile = state.slotToTile[slot] ?? slot;
  return state.colours.get(tile) ?? colourForSlot(tile);
}

function renderStatus() {
  const dot = $('listeningDot');
  const running = state.phase === 'running';
  const speech = running && !!state.last?.isSpeech;
  dot.classList.toggle('listening', running);
  dot.classList.toggle('speech', speech);
  dot.setAttribute('aria-label', running ? (speech ? t('listening_indicator_speech') : t('listening_indicator_silence')) : '');
  $('statusText').textContent = running ? t('status_listening') : t('status_stopped');
}

function visibleSlots(durations) {
  const entries = Object.entries(durations ?? {}).map(([s, ms]) => [Number(s), ms]).filter(([, ms]) => ms >= MIN_DISPLAYED_DURATION_MS);
  entries.sort((a, b) => a[0] - b[0]);
  return entries;
}

function renderSession() {
  if (state.phase === 'setup') return;
  const s = state.last;
  const running = state.phase === 'running';
  const elapsedMs = s ? s.elapsedMs + (running ? Math.max(0, performance.now() - state.lastAt) : 0) : 0;
  $('elapsed').textContent = formatDuration(elapsedMs);
  const visible = visibleSlots(s?.durations);
  const total = Math.max(1, visible.reduce((sum, [, ms]) => sum + ms, 0));
  const speechMs = visible.reduce((sum, [, ms]) => sum + ms, 0);
  if (state.phase === 'summary') {
    $('elapsedCaption').textContent = state.mode === SessionMode.LEVEL_ONLY
      ? t('elapsed_caption_level_summary', Math.round((s?.level?.fractionAbove ?? 0) * 100))
      : t('elapsed_caption_summary', formatDuration(speechMs));
  } else {
    $('elapsedCaption').textContent = t('elapsed_caption_running');
  }
  $('sessionNotice').hidden = !s?.overloaded;
  if (s?.overloaded) $('sessionNotice').textContent = t('web_overloaded');

  if (state.mode === SessionMode.LEVEL_ONLY) {
    renderLevel(s);
    return;
  }
  if (state.tableView) renderRing(visible, total, s, elapsedMs);
  else renderRows(visible, total, s, elapsedMs);

  const footer = $('hintFooter');
  const slotCount = Object.keys(s?.durations ?? {}).length;
  if (state.mode === SessionMode.VOICES && slotCount >= DEFAULT_HARD_MAX_SPEAKERS) {
    footer.textContent = t('speaker_limit_reached_hint', DEFAULT_HARD_MAX_SPEAKERS);
    footer.hidden = false;
  } else if (state.mode === SessionMode.VOICES && visible.length > state.expectedSpeakers) {
    footer.textContent = t('speaker_more_than_expected_hint');
    footer.hidden = false;
  } else {
    footer.hidden = true;
  }
}

// How long to wait, with zero speech detected at all, before swapping the live "listening" dot
// for an explicit "check your microphone" hint -- avoids both a false alarm in the first few
// seconds and a silent multi-minute wait with no diagnosis (see improvements-001.adoc finding 2).
const NO_SOUND_HINT_AFTER_MS = 6000;

function warmupHint(elapsedMs) {
  const p = document.createElement('p');
  p.className = 'placeholder-hint';
  if (!state.everHeardSpeech && elapsedMs > NO_SOUND_HINT_AFTER_MS) {
    p.classList.add('warn');
    p.textContent = t('web_no_sound_yet');
    return p;
  }
  const dot = document.createElement('span');
  dot.className = 'dot listening small';
  const speaking = !!state.last?.isSpeech;
  dot.classList.toggle('speech', speaking);
  const label = document.createElement('span');
  label.textContent = speaking ? t('listening_indicator_speech') : t('listening_indicator_silence');
  p.append(dot, label);
  return p;
}

function buildRow(slot) {
  const row = document.createElement('div');
  row.className = 'row';
  row.dataset.slot = String(slot);
  const name = document.createElement('button');
  name.type = 'button';
  name.className = 'name';
  const swatch = document.createElement('span');
  swatch.className = 'swatch';
  const label = document.createElement('span');
  label.className = 'label';
  name.append(swatch, label);
  name.addEventListener('click', () => openRename(slot));
  const figures = document.createElement('div');
  figures.className = 'figures';
  const bar = document.createElement('div');
  bar.className = 'bar';
  bar.setAttribute('role', 'progressbar');
  bar.setAttribute('aria-valuemin', '0');
  bar.setAttribute('aria-valuemax', '100');
  bar.append(document.createElement('div'));
  const sub = document.createElement('div');
  sub.className = 'sub';
  const turns = document.createElement('span');
  turns.className = 'turns';
  const loud = document.createElement('span');
  loud.className = 'loud';
  sub.append(turns, loud);
  const blended = document.createElement('div');
  blended.className = 'row-hint blended';
  blended.hidden = true;
  const quiet = document.createElement('div');
  quiet.className = 'row-hint quiet';
  quiet.hidden = true;
  row.append(name, figures, bar, sub, blended, quiet);
  return row;
}

function renderRows(visible, total, s, elapsedMs) {
  const list = $('listView');
  if (visible.length === 0) {
    state.rows.clear();
    const p = document.createElement('p');
    p.className = 'placeholder';
    p.textContent = state.phase === 'running' ? t('speaker_warming_up') : t('speaker_empty_state');
    const children = state.phase === 'running' ? [p, warmupHint(elapsedMs)] : [p];
    list.replaceChildren(...children);
    return;
  }
  const keep = new Set(visible.map(([slot]) => slot));
  for (const slot of [...state.rows.keys()]) if (!keep.has(slot)) state.rows.delete(slot);
  const showLoudness = settings.showLoudness(state.mode);
  const ordered = [];
  for (const [slot, ms] of visible) {
    let row = state.rows.get(slot);
    if (!row) { row = buildRow(slot); state.rows.set(slot, row); }
    const colour = slotColour(slot);
    row.style.setProperty('--c', colour);
    const current = state.phase === 'running' && s?.currentSlot === slot;
    row.classList.toggle('current', current);
    row.querySelector('.label').textContent = slotName(slot);
    row.querySelector('.name').setAttribute('aria-label', t('speaker_rename_content_description', slotName(slot)));
    row.querySelector('.name').disabled = state.mode === SessionMode.ADULTS_VS_CHILDREN;
    const pct = Math.round((ms / total) * 100);
    row.querySelector('.figures').textContent = t('speaker_row_detail_format', formatDuration(ms), pct);
    const bar = row.querySelector('.bar');
    bar.setAttribute('aria-valuenow', String(pct));
    bar.setAttribute('aria-label', slotName(slot));
    bar.firstElementChild.style.width = `${pct}%`;
    const turns = s?.turns?.[slot];
    row.querySelector('.turns').textContent = turns ? plural('speaker_row_turns', turns.turns, formatDuration(turns.longestTurnMs)) : '';
    const rel = s?.loudness?.[slot];
    const loud = row.querySelector('.loud');
    if (showLoudness && typeof rel === 'number' && Math.abs(rel) >= SHOW_ABOVE_DB) {
      loud.textContent = rel > 0 ? t('speaker_row_louder_format', Math.round(rel)) : t('speaker_row_quieter_format', Math.round(-rel));
    } else {
      loud.textContent = '';
    }
    const blended = row.querySelector('.blended');
    blended.hidden = !(state.mode === SessionMode.VOICES && s?.blended?.includes(slot));
    if (!blended.hidden) blended.textContent = t('speaker_row_might_be_two_people');
    const quiet = row.querySelector('.quiet');
    quiet.hidden = !(state.phase === 'running' && s?.quiet?.includes(slot));
    if (!quiet.hidden) quiet.textContent = t('speaker_row_quiet_hint');
    ordered.push(row);
  }
  // Stable slot order, rows updated in place (no flicker), like the Android list.
  if (list.children.length !== ordered.length || ordered.some((r, i) => list.children[i] !== r)) list.replaceChildren(...ordered);
}

function renderRing(visible, total, s, elapsedMs) {
  const canvas = $('ring');
  const dark = matchMedia('(prefers-color-scheme: dark)').matches || state.bigscreen;
  const items = visible.map(([slot, ms]) => ({ slot, fraction: ms / total, colour: slotColour(slot), turns: s?.turns?.[slot]?.turns ?? 0, current: state.phase === 'running' && s?.currentSlot === slot }));
  drawRing(canvas, items, { tickColour: dark ? 'rgba(255,255,255,0.7)' : 'rgba(0,0,0,0.55)', trackColour: dark ? 'rgba(255,255,255,0.14)' : 'rgba(51,43,92,0.12)' });
  const legend = $('ringLegend');
  legend.replaceChildren();
  if (visible.length === 0) {
    const p = document.createElement('p');
    p.className = 'placeholder';
    p.textContent = state.phase === 'running' ? t('speaker_warming_up') : t('ring_description_empty');
    legend.append(p);
    if (state.phase === 'running') legend.append(warmupHint(elapsedMs));
    canvas.setAttribute('aria-label', t('ring_description_empty'));
    return;
  }
  const descriptions = [];
  for (const item of items) {
    const el = document.createElement('button');
    el.type = 'button';
    el.className = 'item' + (item.current ? ' current' : '');
    el.style.setProperty('--c', item.colour);
    el.disabled = state.mode === SessionMode.ADULTS_VS_CHILDREN;
    const swatch = document.createElement('span');
    swatch.className = 'swatch';
    const text = document.createElement('span');
    const pct = Math.round(item.fraction * 100);
    const ms = visible.find(([slot]) => slot === item.slot)[1];
    text.textContent = `${slotName(item.slot)} · ${formatDuration(ms)} · ${pct} % · ${item.turns} ${t('web_turns_short')}`;
    el.append(swatch, text);
    el.addEventListener('click', () => openRename(item.slot));
    legend.append(el);
    descriptions.push(t('ring_description_item', slotName(item.slot), pct, item.turns));
  }
  canvas.setAttribute('aria-label', descriptions.join('; '));
}

function renderLevel(s) {
  const level = s?.level;
  const levelDb = level?.levelDb ?? SILENCE_DBFS;
  const lineDb = level?.lineDb ?? settings.tooLoudLineDb;
  const band = level?.band ?? 'BELOW';
  const pos = (db) => `${Math.max(0, Math.min(100, ((db - MIN_LINE_DB) / (MAX_LINE_DB - MIN_LINE_DB)) * 100))}%`;
  $('levelFill').style.width = pos(levelDb);
  $('levelFill').style.setProperty('--band', LEVEL_BAND_COLOURS[band]);
  $('levelLine').style.left = pos(lineDb);
  $('levelLine6').style.left = pos(lineDb - 6);
  const meter = $('levelMeter');
  meter.setAttribute('aria-valuenow', String(Math.round(levelDb)));
  const bandText = t(band === 'ABOVE' ? 'level_band_above' : band === 'NEAR' ? 'level_band_near' : 'level_band_below');
  meter.setAttribute('aria-label', t('level_meter_description', bandText));
  const label = $('bandLabel');
  label.textContent = bandText;
  label.className = `band-label ${band}`;
}

// ------------------------------------------------------------------------------ rename + colours
function openRename(slot) {
  if (state.mode === SessionMode.ADULTS_VS_CHILDREN) return;
  state.renameSlot = slot;
  state.renameColour = slotColour(slot);
  $('renameInput').value = state.names.get(state.slotToTile[slot] ?? slot) ?? '';
  $('renameInput').placeholder = t('speaker_rename_hint');
  renderColourGrid();
  $('dlgRename').showModal();
}

function renderColourGrid() {
  const grid = $('colourGrid');
  grid.replaceChildren();
  const names = t('speaker_color_names');
  PALETTE.forEach((hex, i) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.style.setProperty('--c', hex);
    b.setAttribute('aria-label', names[i] ?? hex);
    const selected = hex.toUpperCase() === (state.renameColour ?? '').toUpperCase();
    b.setAttribute('aria-pressed', String(selected));
    if (selected) { b.textContent = '✓'; b.style.color = contrastingInk(hex); }
    b.addEventListener('click', () => { state.renameColour = hex; renderColourGrid(); });
    grid.append(b);
  });
}

function closeRename(result) {
  const slot = state.renameSlot;
  if (slot === null || result !== 'ok') return;
  const tile = state.slotToTile[slot] ?? slot;
  const name = $('renameInput').value.trim();
  if (name) state.names.set(tile, name); else state.names.delete(tile);
  state.colours.set(tile, state.renameColour);
  renderSession();
  renderTiles();
}

// ------------------------------------------------------------------------------ settings dialog
function openSettings() {
  const dlg = $('dlgSettings');
  for (const r of dlg.querySelectorAll('input[name="vad"]')) r.checked = r.value === settings.vadMode;
  const pct = Math.round(settings.clusteringThreshold * 100);
  $('thresholdRange').value = String(pct);
  $('thresholdOut').textContent = `${pct} %`;
  $('thresholdRange').setAttribute('aria-valuetext', t('rotary_knob_value_description', pct));
  $('thresholdApplies').textContent = state.phase === 'running' ? t('settings_threshold_applies_live') : t('settings_applies_next_session');
  $('chkLoudness').checked = settings.showLoudness(state.mode);
  $('lineDb').value = String(Math.round(settings.tooLoudLineDb));
  $('chkChime').checked = settings.chimeAboveLine;
  $('chkDim').checked = settings.dimWhileRunning;
  dlg.showModal();
}

function wireSettings() {
  const dlg = $('dlgSettings');
  for (const r of dlg.querySelectorAll('input[name="vad"]')) {
    r.addEventListener('change', () => { if (r.checked) { settings.vadMode = r.value; worker.postMessage({ type: 'setVadMode', mode: r.value }); } });
  }
  $('thresholdRange').addEventListener('input', () => {
    const value = Number($('thresholdRange').value) / 100;
    settings.clusteringThreshold = value;
    $('thresholdOut').textContent = `${Math.round(value * 100)} %`;
    $('thresholdRange').setAttribute('aria-valuetext', t('rotary_knob_value_description', Math.round(value * 100)));
    // Touching the knob sets the preset to CUSTOM, unless it lands exactly on a preset (§34.3).
    state.preset = matchingPreset(value);
    settings.groupPreset = state.preset;
    worker.postMessage({ type: 'setThreshold', value });
    renderSetup();
  });
  $('chkLoudness').addEventListener('change', () => { settings.setShowLoudness(state.mode, $('chkLoudness').checked); renderSession(); });
  $('lineDb').addEventListener('change', () => {
    const v = Number($('lineDb').value);
    if (Number.isFinite(v)) { settings.tooLoudLineDb = v; worker.postMessage({ type: 'setLine', lineDb: settings.tooLoudLineDb }); renderSession(); }
  });
  $('chkChime').addEventListener('change', () => { settings.chimeAboveLine = $('chkChime').checked; worker.postMessage({ type: 'setChime', enabled: settings.chimeAboveLine }); });
  $('chkDim').addEventListener('change', () => { settings.dimWhileRunning = $('chkDim').checked; if (!settings.dimWhileRunning) undim(); else armDimming(); });
  $('btnSettingsReset').addEventListener('click', () => {
    settings.resetToDefaults();
    state.preset = settings.groupPreset;
    worker.postMessage({ type: 'setThreshold', value: settings.clusteringThreshold });
    worker.postMessage({ type: 'setVadMode', mode: settings.vadMode });
    worker.postMessage({ type: 'setChime', enabled: settings.chimeAboveLine });
    worker.postMessage({ type: 'setLine', lineDb: settings.tooLoudLineDb });
    openSettings();
    renderSetup();
    renderSession();
  });
  $('btnSettings').addEventListener('click', openSettings);
  $('dlgRename').addEventListener('close', () => closeRename($('dlgRename').returnValue));
  $('btnRenameClear').addEventListener('click', () => { $('renameInput').value = ''; });
}

// ------------------------------------------------------------------------------ big screen, dimming
function toggleBigScreen(force) {
  const on = force ?? !state.bigscreen;
  state.bigscreen = on;
  document.body.classList.toggle('bigscreen', on);
  if (on) document.documentElement.requestFullscreen?.().catch(() => {});
  else if (document.fullscreenElement) document.exitFullscreen?.().catch(() => {});
  renderSession();
}

function armDimming() {
  disarmDimming();
  if (!settings.dimWhileRunning || state.phase !== 'running') return;
  state.dimTimer = setTimeout(() => document.body.classList.add('dimmed'), DIM_AFTER_MS);
}

function undim() {
  document.body.classList.remove('dimmed');
  armDimming();
}

function disarmDimming() {
  if (state.dimTimer) clearTimeout(state.dimTimer);
  state.dimTimer = null;
  document.body.classList.remove('dimmed');
}

// ------------------------------------------------------------------------------ worker events
function showLoadNotice(text, error = false) {
  const n = $('loadNotice');
  n.textContent = text;
  n.hidden = !text;
  n.classList.toggle('error', error);
}

worker.onmessage = (e) => {
  const m = e.data;
  switch (m.type) {
    case 'ready':
      state.workerReady = true;
      state.embedderLoaded = m.embedderLoaded;
      state.classifierAvailable = m.classifierAvailable;
      if (state.mode === SessionMode.ADULTS_VS_CHILDREN && !m.classifierAvailable) { state.mode = SessionMode.VOICES; settings.sessionMode = state.mode; }
      showLoadNotice('');
      renderSetup();
      break;
    case 'state':
      state.last = m;
      state.lastAt = performance.now();
      if (m.isSpeech) state.everHeardSpeech = true;
      if (state.phase === 'running' && !m.running) { /* stop acknowledged */ }
      renderStatus();
      renderSession();
      break;
    case 'enrolProgress':
      tileStatus(m.tile, `${t('enrolment_recording')} ${(m.speechMs / 1000).toFixed(1)} s`);
      break;
    case 'enrolled':
      state.seeds.set(m.tile, m.seed);
      state.enrolling = null;
      renderTiles();
      if (state.phase !== 'running') capture.stop();
      break;
    case 'enrolFailed':
      state.enrolling = null;
      renderTiles();
      tileStatus(m.tile, t('enrolment_failed'));
      if (state.phase !== 'running') capture.stop();
      break;
    case 'chime':
      capture.chime();
      break;
    case 'lineSet':
      settings.tooLoudLineDb = m.lineDb;
      $('levelNote').textContent = t('level_too_loud_set');
      break;
    case 'error':
      if (m.fatal) showLoadNotice(t('web_loading_failed') + ` (${m.message})`, true);
      else console.error('pipeline:', m.message);
      break;
    default:
      break;
  }
};
worker.onerror = (e) => showLoadNotice(t('web_loading_failed') + ` (${e.message ?? 'worker error'})`, true);

// ------------------------------------------------------------------------------ boot
function wireControls() {
  $('btnStart').addEventListener('click', startSession);
  $('btnStop').addEventListener('click', stopSession);
  $('btnNewSession').addEventListener('click', newSession);
  $('btnTooLoud').addEventListener('click', () => worker.postMessage({ type: 'lineToCurrent' }));
  $('btnTableView').addEventListener('click', () => {
    state.tableView = !state.tableView;
    settings.setTableView(state.tableView);
    $('btnTableView').setAttribute('aria-pressed', String(state.tableView));
    $('btnTableView').textContent = state.tableView ? t('action_list_view') : t('action_table_view');
    showView();
  });
  $('btnBigScreen').addEventListener('click', () => toggleBigScreen());
  $('micSelect').addEventListener('change', async () => {
    state.micDeviceId = $('micSelect').value || null;
    if (state.phase !== 'running' && state.enrolling === null) await capture.stop();
  });
  document.addEventListener('keydown', (e) => {
    const typing = ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName) || document.querySelector('dialog[open]');
    if (e.key === 'Escape' && state.bigscreen) { toggleBigScreen(false); return; }
    if (!typing && (e.key === 'f' || e.key === 'F') && state.phase !== 'setup') { e.preventDefault(); toggleBigScreen(); }
  });
  document.addEventListener('fullscreenchange', () => { if (!document.fullscreenElement && state.bigscreen) toggleBigScreen(false); });
  for (const ev of ['pointerdown', 'keydown']) document.addEventListener(ev, () => { if (document.body.classList.contains('dimmed')) undim(); else if (state.phase === 'running') armDimming(); }, { passive: true });
  window.addEventListener('resize', () => { if (state.tableView) renderSession(); });
  navigator.mediaDevices?.addEventListener?.('devicechange', refreshMicrophones);
  window.addEventListener('pagehide', () => { capture.stop(); });
}

function registerServiceWorker() {
  if (!('serviceWorker' in navigator) || !isSecureContext) return;
  navigator.serviceWorker.register(new URL('../../sw.js', import.meta.url), { scope: new URL('../../', import.meta.url).pathname })
    .then(() => navigator.serviceWorker.ready)
    .then(() => { $('offlineStatus').textContent = t('web_offline_ready'); })
    .catch(() => { /* offline support is optional */ });
}

function boot() {
  initLanguage();
  $('replayNotice').hidden = !REPLAY_MODE;
  state.tableView = settings.tableView(matchMedia('(orientation: landscape)').matches && window.innerWidth > 900);
  $('btnTableView').setAttribute('aria-pressed', String(state.tableView));
  wireControls();
  wireSettings();
  retranslate();
  showLoadNotice(t('web_loading_models'));
  worker.postMessage({ type: 'init', mode: state.mode, vadMode: settings.vadMode });
  refreshMicrophones();
  registerServiceWorker();
  setInterval(() => { if (state.phase === 'running') renderSession(); }, 250);
  showView();
}

boot();
