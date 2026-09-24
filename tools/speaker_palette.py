#!/usr/bin/env python3
"""Verify the twelve speaker colours are telling-people-apart safe (DEVELOPMENT_PLAN.md §38.3).

Slots 1-8 are the Okabe-Ito set, unchanged and not ours to change: it is the published
colour-blind-safe standard §34.7 chose, and the clusterer's hard cap is 8 speakers
(OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS), so these eight are the only colours the app ever
assigns by itself.

Slots 9-12 are *hand-pick swatches only* -- they appear in SpeakerColorPicker and nowhere else.
Until 2026-09-24 they were the old indigo brand's own hexes; the brand is magenta now
(BRANDING.md), so they were re-derived. They are chosen to maximise the smallest perceptual
distance (Oklab dE) between any pair that involves one of them, measured under normal vision and
under simulated protanopia, deuteranopia and tritanopia (Machado et al. 2009, severity 1.0).

    old four (indigo)   min separation 0.0285   -- #0072B2 vs #7B6BC4 collide for a protanope
    new four            min separation 0.0866   -- 3x better

What the search taught us, recorded so nobody redoes it (§38.3):
  * Lightness, not hue, does the separating inside one palette. A set at equal lightness -- the
    rule that governs the *cross-project* brand hues -- scores 0.0365, barely above the old four.
  * A ladder at the brand hue is impossible: its light end (L>.8) washes out against white.
  * The brand hue is already occupied in the palette -- Okabe-Ito's reddish purple #CC79A7 is at
    hue 346.3, 1.3 deg from the brand. The brand itself (L .52) clears it on lightness (dE 0.16).
  * A free optimiser reaches for dark olive (hue ~110): perceptually roomy, visually wrong for
    this app, so that band is excluded by hand.
  * The floor of 0.020 in the full palette is the Okabe-Ito pink/grey pair under deuteranopia.
    It is inherent to that standard and out of scope here.

    python3 tools/speaker_palette.py           # report
    python3 tools/speaker_palette.py --check   # exit 1 if the repo's palettes drift or regress
"""
import argparse, itertools, math, re, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from brand_palette import hex_to_rgb, rgb_to_hex, rgb_to_oklab, luminance, contrast, _s2l, _l2s, _mv

ROOT = Path(__file__).resolve().parent.parent

OKABE = ['#E69F00', '#56B4E9', '#009E73', '#F0E442', '#0072B2', '#D55E00', '#CC79A7', '#999999']
EXTRA = ['#1A4901', '#602D93', '#D4BB82', '#984979']   # forest, purple, sand, BRAND magenta
# Order matters only for the picker's 4-column grid: this keeps the brand magenta out of the
# cell directly under Okabe-Ito's reddish purple, the one other colour at its hue.
PALETTE = OKABE + EXTRA
MIN_SEPARATION = 0.085          # what EXTRA achieves; a regression below this fails --check

_CVD = {
    'protan': ((0.152286, 1.052583, -0.204868), (0.114503, 0.786281, 0.099216), (-0.003882, -0.048116, 1.051998)),
    'deutan': ((0.367322, 0.860646, -0.227968), (0.280085, 0.672501, 0.047413), (-0.011820, 0.042940, 0.968881)),
    'tritan': ((1.255528, -0.076749, -0.178779), (-0.078411, 0.930809, 0.147602), (0.004733, 0.691367, 0.303900)),
}

def simulate(h, kind):
    if kind is None: return h
    lin = tuple(_s2l(c) for c in hex_to_rgb(h))
    return rgb_to_hex(tuple(_l2s(max(0, min(1, c))) for c in _mv(_CVD[kind], lin)))

def d_eok(a, b):
    return math.dist(rgb_to_oklab(hex_to_rgb(a)), rgb_to_oklab(hex_to_rgb(b)))

# The luminance at which black and white ink are equally legible. WCAG 2.1 contrast is
# (L1+0.05)/(L2+0.05): white on Y gives 1.05/(Y+0.05), black gives (Y+0.05)/0.05, and the two
# curves cross at sqrt(1.05*0.05) - 0.05. Picking the ink by this number is the same thing as
# picking whichever ink has more contrast, so it is derived, never tuned (§38.7).
INK_CROSSOVER_LUMINANCE = math.sqrt(1.05 * 0.05) - 0.05

def ink(h):
    """What SpeakerColorPicker.contrastingInk() will draw on this swatch."""
    return '#000000' if luminance(h) > INK_CROSSOVER_LUMINANCE else '#FFFFFF'

# The ink draws a check mark -- a graphical object, so WCAG 1.4.11 asks 3:1, not the 4.5:1 that
# text would need. At the crossover every swatch gets the better of the two inks by construction,
# so this is a real bar for all twelve, not just the hand-picks: the floor is 5.19:1 (slot 5).
# It was 3.06 for slot 7 and 2.85 for slot 8 while the threshold was 0.35 (§38.3, §38.7).
INK_MIN = 3.0

def report():
    vis = (None, 'protan', 'deutan', 'tritan')
    print('slot  hex       ink     ink contrast   nearest other colour (worst vision type)')
    worst_extra = 1.0
    for i, h in enumerate(PALETTE, 1):
        near = min(((min(d_eok(simulate(h, k), simulate(o, k)) for k in vis), o)
                    for j, o in enumerate(PALETTE, 1) if j != i))
        tag = '' if i <= 8 else '  <- hand-pick swatch'
        if i > 8: worst_extra = min(worst_extra, near[0])
        print(f'{i:>4}  {h}   {"black" if ink(h)=="#000000" else "white"}   '
              f'{contrast(h, ink(h)):5.2f}:1      {near[0]:.4f} to {near[1]}{tag}')
    print(f'\nsmallest separation involving a hand-pick swatch: {worst_extra:.4f} '
          f'(target >= {MIN_SEPARATION})')
    floor = min((min(d_eok(simulate(a, k), simulate(b, k)) for k in vis), a, b)
                for a, b in itertools.combinations(PALETTE, 2))
    print(f'palette floor: {floor[0]:.4f} between {floor[1]} and {floor[2]} '
          f'(Okabe-Ito\'s own, out of scope)')
    return worst_extra

def sources():
    """Where the twelve are written down; all must agree."""
    xml = (ROOT / 'app/src/main/res/values/colors.xml').read_text()
    android = [re.search(rf'name="speaker_{i}">(#[0-9A-Fa-f]{{6}})<', xml).group(1).upper()
               for i in range(1, 13)]
    js = (ROOT / 'web/js/ui/colours.js').read_text()
    block = js.split('PALETTE = Object.freeze([')[1].split('])')[0]
    web = [m.upper() for m in re.findall(r"'(#[0-9A-Fa-f]{6})'", block)]
    return {'android colors.xml': android, 'web colours.js': web}

def ink_thresholds():
    """The crossover as each app writes it down; both must equal the derivation above."""
    pat = r'INK_CROSSOVER_LUMINANCE\s*[=:]?\s*=\s*([0-9.]+)'
    out = {}
    for name, rel in (('ink SpeakerColorPicker', 'app/src/main/java/com/example/laberampel/SpeakerColorPicker.kt'),
                      ('ink colours.js', 'web/js/ui/colours.js')):
        m = re.search(pat, (ROOT / rel).read_text())
        out[name] = float(m.group(1)) if m else None
    return out

def main():
    ap = argparse.ArgumentParser(); ap.add_argument('--check', action='store_true')
    args = ap.parse_args()
    worst = report()
    bad = 0
    print()
    for name, got in sources().items():
        ok = got == [c.upper() for c in PALETTE]
        print(f'{name:22s} {"matches" if ok else "DRIFTED: " + str(got)}')
        bad += not ok
    for name, got in ink_thresholds().items():
        ok = got is not None and abs(got - INK_CROSSOVER_LUMINANCE) < 5e-9
        print(f'{name:22s} {"matches" if ok else f"DRIFTED: {got} != {INK_CROSSOVER_LUMINANCE}"}')
        bad += not ok
    for i, h in enumerate(PALETTE, 1):
        r = contrast(h, ink(h))
        if r < INK_MIN:
            print(f'FAIL slot {i} {h}: check-mark contrast {r:.2f} < {INK_MIN}')
            bad += 1
    if worst < MIN_SEPARATION:
        print(f'FAIL separation {worst:.4f} < {MIN_SEPARATION}'); bad += 1
    print('\n' + ('all checks passed' if not bad else f'{bad} problem(s)'))
    return 1 if (args.check and bad) else 0

if __name__ == '__main__':
    sys.exit(main())
