#!/usr/bin/env python3
"""Regenerate the Play listing's two brand images from the app's own sources (§38.4).

    python3 tools/render_store_assets.py

  * ic_launcher_hires_512.png  -- rendered from the adaptive-icon vectors themselves
    (ic_launcher_background.xml + ic_launcher_foreground.xml), so the 512 px listing icon can
    never drift from what the launcher draws.
  * feature_graphic_1024x500.png -- recoloured in place: every pixel that belonged to the old
    indigo brand is moved to the new brand hue in OKLCH, keeping its lightness *relationship*
    (so the panel band and all the anti-aliased edges survive) while white text and the three
    literal dot colours are left untouched because their hue is nowhere near the old brand's.

The screenshots under store_listing/screenshots/ are NOT regenerated here: they are device
captures and need a real run on the emulator or the Pixel (STATUS.md).
"""
import re, subprocess, sys, tempfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from brand_palette import hex_to_rgb, rgb_to_hex, rgb_to_oklab, oklab_to_rgb

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / 'app/src/main/res/drawable'
OUT = ROOT / 'store_listing/assets'

OLD_BRAND, NEW_BRAND = '#332B5C', '#984979'

def vector_to_svg(*xml_paths, size=512):
    """The adaptive icon's vectors are flat <path> lists on a 108x108 viewport: inline them."""
    body = []
    for p in xml_paths:
        t = p.read_text()
        for m in re.finditer(r'<path\b(.*?)/>', t, re.S):
            attrs = m.group(1)
            fill = re.search(r'android:fillColor="([^"]+)"', attrs)
            data = re.search(r'android:pathData="([^"]+)"', attrs, re.S)
            if not (fill and data): continue
            c = fill.group(1)
            if len(c) == 9 and c.startswith('#'): c = '#' + c[3:]       # #AARRGGBB -> #RRGGBB
            body.append(f'<path fill="{c}" d="{" ".join(data.group(1).split())}"/>')
    # The launcher masks the 108x108 canvas to a 72x72 safe zone; Play wants the full square.
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" '
            f'viewBox="0 0 108 108">' + ''.join(body) + '</svg>')

def render_icon():
    svg = vector_to_svg(RES / 'ic_launcher_background.xml', RES / 'ic_launcher_foreground.xml')
    with tempfile.NamedTemporaryFile('w', suffix='.svg', delete=False) as f:
        f.write(svg); tmp = f.name
    dst = OUT / 'ic_launcher_hires_512.png'
    subprocess.run(['inkscape', tmp, '--export-type=png', '--export-width=512',
                    '--export-height=512', f'--export-filename={dst}'],
                   check=True, capture_output=True)
    Path(tmp).unlink()
    print(f'wrote {dst.relative_to(ROOT)}')

def recolour_feature_graphic():
    from PIL import Image
    src = OUT / 'feature_graphic_1024x500.png'
    im = Image.open(src).convert('RGB')
    oL, oa, ob = rgb_to_oklab(hex_to_rgb(OLD_BRAND))
    nL, na, nb = rgb_to_oklab(hex_to_rgb(NEW_BRAND))
    import math
    oC, oH = math.hypot(oa, ob), math.atan2(ob, oa)
    nC, nH = math.hypot(na, nb), math.atan2(nb, na)
    cache, px = {}, im.load()
    w, h = im.size
    for y in range(h):
        for x in range(w):
            rgb = px[x, y]
            if rgb in cache: px[x, y] = cache[rgb]; continue
            L, a, b = rgb_to_oklab(tuple(c / 255 for c in rgb))
            C, H = math.hypot(a, b), math.atan2(b, a)
            deg = math.degrees(H) % 360
            if C < 0.015 or not (265 <= deg <= 310):        # white text, dots: leave alone
                cache[rgb] = rgb; continue
            L2 = min(1.0, max(0.0, L + (nL - oL)))           # same shift the brand itself made
            C2 = C * (nC / oC)
            out = oklab_to_rgb((L2, C2 * math.cos(nH), C2 * math.sin(nH)))
            val = tuple(round(max(0, min(1, v)) * 255) for v in out)
            cache[rgb] = val; px[x, y] = val
    im.save(src)
    print(f'rewrote {src.relative_to(ROOT)} ({len(cache)} distinct colours mapped)')

if __name__ == '__main__':
    render_icon()
    recolour_feature_graphic()
