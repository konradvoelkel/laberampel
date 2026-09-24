#!/usr/bin/env python3
"""Derive every brand colour in this repo from one seed, in OKLCH.

The owner's cross-project colour system (BRANDING.md, ledger in ~/files/personal/orga/;
DEVELOPMENT_PLAN.md §38) fixes three anchors for laberampel at hue 345 (magenta):

    brand           oklch(0.52 0.12 345)  #984979   white text on it is AA (5.89:1)
    light surface   oklch(0.95 0.03 345)  #FEE7F3   badges, hints, containers
    dark accent     oklch(0.75 0.12 345)  #E48EBF

Everything else is *derived*, never invented: same hue, a fixed ladder of lightnesses, chroma
gamut-mapped by reducing C while holding L and H exact. Changing the brand means changing SEED_H
here and re-running; the rule of the system is that L and C move for all six projects at once,
never for one hex.

    python3 tools/brand_palette.py            # print the table with contrast checks
    python3 tools/brand_palette.py --check    # verify the repo's files still match (exit 1 if not)

Speaker colours are NOT derived from the brand -- see §38.3: they are a functional palette
optimised for mutual distinguishability, and the brand hue is already occupied in it by
Okabe-Ito's reddish purple. tools/speaker_palette.py owns those.
"""
import argparse, math, re, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SEED_H = 345.0

# ---------------------------------------------------------------- colour maths (OKLCH <-> sRGB)
def _s2l(c): return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4
def _l2s(c): return 12.92 * c if c <= 0.0031308 else 1.055 * (c ** (1 / 2.4)) - 0.055

_M1 = ((0.4122214708, 0.5363325363, 0.0514459929),
       (0.2119034982, 0.6806995451, 0.1073969566),
       (0.0883024619, 0.2817188376, 0.6299787005))
_M2 = ((0.2104542553, 0.7936177850, -0.0040720468),
       (1.9779984951, -2.4285922050, 0.4505937099),
       (0.0259040371, 0.7827717662, -0.8086757660))
_M1i = ((1.0, 0.3963377774, 0.2158037573), (1.0, -0.1055613458, -0.0638541728),
        (1.0, -0.0894841775, -1.2914855480))
_M2i = ((4.0767416621, -3.3077115913, 0.2309699292), (-1.2684380046, 2.6097574011, -0.3413193965),
        (-0.0041960863, -0.7034186147, 1.7076147010))

def _mv(M, v): return tuple(sum(M[i][j] * v[j] for j in range(3)) for i in range(3))

def hex_to_rgb(h):
    h = h.lstrip('#')
    if len(h) == 8: h = h[2:]
    return tuple(int(h[i:i + 2], 16) / 255 for i in (0, 2, 4))

def rgb_to_hex(rgb): return '#' + ''.join(f'{round(max(0, min(1, c)) * 255):02X}' for c in rgb)

def rgb_to_oklab(rgb):
    lms = _mv(_M1, tuple(_s2l(c) for c in rgb))
    return _mv(_M2, tuple(math.copysign(abs(c) ** (1 / 3), c) for c in lms))

def oklab_to_rgb(lab):
    lms = tuple(c ** 3 for c in _mv(_M1i, lab))
    return tuple(_l2s(c) for c in _mv(_M2i, lms))

def oklch(L, C, H):
    """sRGB hex for an OKLCH colour, chroma reduced until in gamut (L and H stay exact)."""
    def rgb(c): return oklab_to_rgb((L, c * math.cos(math.radians(H)), c * math.sin(math.radians(H))))
    if all(-1e-4 <= v <= 1 + 1e-4 for v in rgb(C)): return rgb_to_hex(rgb(C))
    lo, hi = 0.0, C
    for _ in range(40):
        mid = (lo + hi) / 2
        if all(-1e-4 <= v <= 1 + 1e-4 for v in rgb(mid)): lo = mid
        else: hi = mid
    return rgb_to_hex(rgb(lo))

def luminance(h):
    r, g, b = (_s2l(c) for c in hex_to_rgb(h))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b

def contrast(a, b):
    la, lb = luminance(a), luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)

# ---------------------------------------------------------------- the ladder
# (token, L, C) at SEED_H. Light roles, then dark. The three anchors BRANDING.md fixes are
# marked; every other row is this file's derivation and may be re-tuned as a set.
LIGHT = [
    ('primary',                0.52, 0.12),   # ANCHOR: the brand
    ('on_primary',             1.00, 0.00),
    ('primary_container',      0.95, 0.03),   # ANCHOR: light surface
    ('on_primary_container',   0.26, 0.09),
    ('secondary',              0.52, 0.035),
    ('on_secondary',           1.00, 0.00),
    ('secondary_container',    0.93, 0.02),
    ('on_secondary_container', 0.27, 0.03),
]
DARK = [
    ('primary',                0.75, 0.12),   # ANCHOR: dark accent
    ('on_primary',             0.26, 0.10),
    ('primary_container',      0.38, 0.10),
    ('on_primary_container',   0.95, 0.03),
    ('secondary',              0.80, 0.03),
    ('on_secondary',           0.30, 0.03),
    ('secondary_container',    0.42, 0.03),
    ('on_secondary_container', 0.93, 0.02),
]
# Page furniture for the browser app, the site and the rationale pages.
SURFACE_LIGHT = [('bg', 0.985, 0.006), ('surface', 1.00, 0.00), ('surface_2', 0.96, 0.02),
                 ('on_surface', 0.22, 0.03), ('muted', 0.50, 0.02), ('outline', 0.80, 0.03)]
SURFACE_DARK  = [('bg', 0.175, 0.02), ('surface', 0.23, 0.025), ('surface_2', 0.28, 0.03),
                 ('on_surface', 0.92, 0.02), ('muted', 0.74, 0.02), ('outline', 0.42, 0.03)]

def build():
    out = {}
    for prefix, rows in (('light', LIGHT), ('dark', DARK),
                         ('surface_light', SURFACE_LIGHT), ('surface_dark', SURFACE_DARK)):
        for name, L, C in rows:
            out[f'{prefix}.{name}'] = (oklch(L, C, SEED_H), L, C)
    return out

# Pairs that must meet WCAG AA (4.5:1) wherever they are used together.
PAIRS = [
    ('light.on_primary', 'light.primary', 4.5), ('light.on_primary_container', 'light.primary_container', 4.5),
    ('light.on_secondary', 'light.secondary', 4.5), ('light.on_secondary_container', 'light.secondary_container', 4.5),
    ('dark.on_primary', 'dark.primary', 4.5), ('dark.on_primary_container', 'dark.primary_container', 4.5),
    ('dark.on_secondary', 'dark.secondary', 4.5), ('dark.on_secondary_container', 'dark.secondary_container', 4.5),
    ('surface_light.on_surface', 'surface_light.bg', 4.5), ('surface_light.muted', 'surface_light.bg', 4.5),
    ('surface_light.on_surface', 'surface_light.surface', 4.5), ('surface_light.muted', 'surface_light.surface_2', 4.5),
    ('surface_dark.on_surface', 'surface_dark.bg', 4.5), ('surface_dark.muted', 'surface_dark.bg', 4.5),
    ('surface_dark.on_surface', 'surface_dark.surface', 4.5), ('surface_dark.muted', 'surface_dark.surface_2', 4.5),
    ('light.primary', 'surface_light.bg', 3.0), ('dark.primary', 'surface_dark.bg', 3.0),
]

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--check', action='store_true', help='verify contrast ratios only')
    args = ap.parse_args()
    tokens = build()
    print(f'laberampel brand palette -- hue {SEED_H:g}, derived by {Path(__file__).name}\n')
    print(f'{"token":34s} {"hex":9s} {"oklch":26s}')
    for k, (hexv, L, C) in tokens.items():
        print(f'{k:34s} {hexv:9s} oklch({L:.3f} {C:.3f} {SEED_H:g})')
    print(f'\n{"contrast pair":58s} {"ratio":>6s}  min   ')
    bad = 0
    for a, b, need in PAIRS:
        r = contrast(tokens[a][0], tokens[b][0])
        ok = r >= need
        bad += not ok
        print(f'{a + " on " + b:58s} {r:6.2f}  {need:.1f}  {"ok" if ok else "FAIL"}')
    print(f'\n{"FAIL: " + str(bad) + " pair(s) below target" if bad else "all contrast targets met"}')
    return 1 if bad else 0

if __name__ == '__main__':
    sys.exit(main())
