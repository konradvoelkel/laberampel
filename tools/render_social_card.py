#!/usr/bin/env python3
"""Render the Open Graph / Twitter sharing cards for laberampel.de (§45).

    python3 tools/render_social_card.py            # write site/social/card-{en,de}.png
    python3 tools/render_social_card.py --check    # verify the committed PNGs are current

1200x630 is the size every crawler (Facebook, LinkedIn, Mastodon, Signal, WhatsApp, Slack,
X) scales from; below 600x315 several of them fall back to the small square card. The image
is committed because site/build.sh may not assume inkscape is installed -- the same deal as
the Play listing assets (tools/render_store_assets.py).

Not one colour is typed here (§38): the magenta comes from tools/brand_palette.py, the three
bars from the speaker palette's Okabe-Ito eight (tools/speaker_palette.py), which is also what
the app icon draws. The bars are the app's own picture of itself -- three voices, three shares
of the room -- so the card shows what the product does rather than a logo.
"""
import argparse, hashlib, subprocess, sys, tempfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from brand_palette import build as brand_tokens
from speaker_palette import OKABE

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / 'site/social'
W, H = 1200, 630

def site_domain():
    """The card prints the domain, so it reads it where site/site.env says it is kept.

    bubatzblick's equivalent (deploy/img/og.py) deliberately keeps the domain *out* of its card,
    which is the cheaper choice: its image survives a rename untouched. This card shows it,
    because a link shared where the URL itself is hidden (a Mastodon card, a Slack unfurl) should
    still say where it goes -- the cost is that a domain change means re-rendering, which is why
    the string is read rather than typed. site/build.sh checks the HTML against the same file.
    """
    env = ROOT / 'site/site.env'
    if not env.exists():  # gitignored; a fresh clone reads the template
        env = ROOT / 'site/site.env.example'
    for line in env.read_text(encoding='utf-8').splitlines():
        if line.startswith('SITE_DOMAIN='):
            return line.split('=', 1)[1].strip()
    raise SystemExit('render_social_card: no SITE_DOMAIN in site/site.env')

# The wording is the pages' own: <title> and <meta name="description"> compressed to what fits
# on a card at thumbnail size. Keep in step with site/index.html and site/de.html. Lines must
# stay inside TEXT_W -- check_fit() measures them and refuses to render a card whose text would
# run under the bars, which is how the first draft of this image was wrong.
TEXT_X, TEXT_W, BAR_X = 80, 600, 720
CARDS = {
    'en': {
        'name': 'Laberampel',
        'lede': ['Who spoke how much \u2014 measured', 'live, on your own device.'],
        'claim': 'Nothing recorded. Nothing sent.',
    },
    'de': {
        'name': 'Laberampel',
        'lede': ['Wer wie viel geredet hat \u2014 live', 'gemessen, auf dem eigenen Ger\u00e4t.'],
        'claim': 'Nichts aufgenommen. Nichts gesendet.',
    },
}
FAMILY = 'Noto Sans, DejaVu Sans, Liberation Sans, sans-serif'
# (text, size, bold) of every line, so one measurement pass covers the whole card.
def lines(card):
    yield card['name'], 86, True
    for l in card['lede']:
        yield l, 34, False
    yield card['claim'], 30, True
    yield site_domain(), 28, False

def check_fit(lang):
    """Refuse to render text that would run into the bar column (fonts differ per machine)."""
    from PIL import ImageFont
    def font(size, bold):
        for name in ('NotoSans', 'DejaVuSans', 'LiberationSans'):
            for path in (f'/usr/share/fonts/truetype/noto/{name}-{"Bold" if bold else "Regular"}.ttf',
                         f'/usr/share/fonts/truetype/dejavu/{name}{"-Bold" if bold else ""}.ttf',
                         f'/usr/share/fonts/truetype/liberation/{name}-{"Bold" if bold else "Regular"}.ttf'):
                if Path(path).exists():
                    return ImageFont.truetype(path, size)
        return None
    for text, size, bold in lines(CARDS[lang]):
        f = font(size, bold)
        if f is None:
            print('render_social_card: no measurable font installed; skipping the fit check')
            return
        w = f.getlength(text)
        if w > TEXT_W:
            raise SystemExit(f'render_social_card: {lang}: "{text}" is {w:.0f}px wide, '
                             f'more than the {TEXT_W}px text column -- shorten it or drop the size')

def svg(lang):
    t = brand_tokens()
    brand = t['light.primary'][0]               # #984979, white on it is AA (5.89:1)
    deep = t['light.on_primary_container'][0]   # same hue, far darker: the gradient's foot
    tint = t['light.primary_container'][0]      # near-white magenta for the quieter lines
    white = t['light.on_primary'][0]
    card = CARDS[lang]
    # Three bars, long/medium/short, in the icon's own proportions (web/icons/icon.svg) at card
    # scale: the first voice filled the room, the third barely got a word in. The group is
    # centred vertically; 62px tall bars still read at the ~250px thumbnail a timeline shows.
    bars = ''.join(
        f'<rect x="{BAR_X}" y="{174 + i * 110}" width="{w}" height="62" rx="31" fill="{OKABE[i]}"/>'
        for i, w in enumerate((400, 258, 174)))
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
<stop offset="0" stop-color="{brand}"/><stop offset="1" stop-color="{deep}"/>
</linearGradient></defs>
<rect width="{W}" height="{H}" fill="url(#g)"/>
{bars}
<g font-family="{FAMILY}">
<text x="{TEXT_X}" y="200" font-size="86" font-weight="700" fill="{white}">{card['name']}</text>
<text x="{TEXT_X}" y="288" font-size="34" fill="{white}">{card['lede'][0]}</text>
<text x="{TEXT_X}" y="334" font-size="34" fill="{white}">{card['lede'][1]}</text>
<text x="{TEXT_X}" y="428" font-size="30" font-weight="600" fill="{tint}">{card['claim']}</text>
<text x="{TEXT_X}" y="540" font-size="28" fill="{tint}" opacity="0.85">{site_domain()}</text>
</g>
</svg>'''

def render(lang, dst):
    check_fit(lang)
    with tempfile.NamedTemporaryFile('w', suffix='.svg', delete=False, encoding='utf-8') as f:
        f.write(svg(lang)); tmp = f.name
    subprocess.run(['inkscape', tmp, '--export-type=png', f'--export-width={W}',
                    f'--export-height={H}', f'--export-filename={dst}'],
                   check=True, capture_output=True)
    Path(tmp).unlink()

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--check', action='store_true',
                    help='re-render into a temporary directory and compare (exit 1 if stale)')
    args = ap.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    bad = False
    for lang in CARDS:
        dst = OUT / f'card-{lang}.png'
        if args.check:
            with tempfile.TemporaryDirectory() as d:
                fresh = Path(d) / 'c.png'
                render(lang, fresh)
                have = dst.read_bytes() if dst.exists() else b''
                if hashlib.sha256(have).digest() != hashlib.sha256(fresh.read_bytes()).digest():
                    print(f'STALE  {dst.relative_to(ROOT)} -- re-run without --check'); bad = True
                else:
                    print(f'ok     {dst.relative_to(ROOT)}')
        else:
            render(lang, dst)
            print(f'wrote {dst.relative_to(ROOT)} ({dst.stat().st_size // 1024} kB)')
    return 1 if bad else 0

if __name__ == '__main__':
    sys.exit(main())
