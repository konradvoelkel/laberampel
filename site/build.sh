#!/usr/bin/env bash
# Assembles the static tree for laberampel.de (DEVELOPMENT_PLAN.md §37) into OUT (default
# site/dist, gitignored):
#   /                 site/index.html, de.html, impressum.html, site.css, robots.txt, icons/
#                     and sitemap.xml, generated from the pages' canonical URLs (robots.txt names it)
#   /social/          the Open Graph cards every page points at (tools/render_social_card.py)
#   /privacy          privacy.html rendered by pandoc from PRIVACY_POLICY.md (minus its
#                     maintainers' preamble) -- so the hosted policy cannot drift from the file
#   /docs/rationale/  docs/rationale/*.html at the path the browser app links (../docs/rationale)
#   /app/             web/ without tests, scripts and package files; sw.js CACHE_VERSION stamped
#                     with a hash of the tree so a release invalidates the offline cache by itself
#   /download/        the release APKs (arm64-v8a and universal) named with the versionName,
#                     plus SHA256SUMS
# Then precompresses text files (brotli, zstd, gzip) for Caddy's `precompressed`.
# Needs: a release build (./gradlew assembleRelease), web/vendor/ (web/scripts/fetch_vendored_deps.sh),
# pandoc, rsync, zstd. Deploying is site/deploy.sh. Nothing here touches the network.
set -euo pipefail
repo="$(cd "$(dirname "$0")/.." && pwd)"
# site.env is the one place that names the domain (its own comment says so). The pages carry
# absolute og:url/og:image URLs because crawlers resolve nothing relative, so the check at the
# bottom of this script holds them against SITE_DOMAIN rather than trusting them.
# site.env is gitignored (it names the deploy host); a fresh clone builds from the template.
envfile="$repo/site/site.env"; [ -f "$envfile" ] || envfile="$repo/site/site.env.example"
# shellcheck source=site/site.env.example
. "$envfile"
out="${1:-$repo/site/dist}"
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac

# The version this SITE describes -- which is the version that is *published*, not necessarily
# the one the source tree is at. Between releases they differ: after v0.1.1 shipped, the tree
# moved to 0.1.2 so a rebuild could never be confused with the published bytes (§38.5, §38.6),
# and a pages-only deploy of e.g. an Impressum fix would otherwise be blocked by the APK check
# below demanding a 0.1.2 release that has no reason to exist yet. DOWNLOAD_VERSION=0.1.1 says
# "describe the published release"; pair it with deploy.sh KEEP_DOWNLOAD=1 so /download/ is
# left alone on the server, and with APK_BUILD_DATE if the local APKs are not the published
# ones. Omitted, everything behaves as before and a full release deploy is unchanged. (§39.1)
source_version=$(sed -nE 's/^\s*versionName\s*=\s*"([^"]+)".*/\1/p' "$repo/app/build.gradle.kts")
[ -n "$source_version" ] || { echo "build.sh: versionName not found in app/build.gradle.kts" >&2; exit 1; }
version="${DOWNLOAD_VERSION:-$source_version}"
[ "$version" = "$source_version" ] ||
  echo "build.sh: describing published version $version (source tree is $source_version)"
apkdir="$repo/app/build/outputs/apk/release"
if [ -n "${KEEP_DOWNLOAD:-}" ]; then
  # Pages-only deploy: /download/ stays as it is on the server, so the local APKs are not what
  # the site describes and must not feed it. Before this branch the page's MB figures were read
  # from whatever release build happened to sit here -- 88 MB for a published 86 MB, 2026-12-10.
  # The published figures come in explicitly: `curl -sI .../download/<apk>` gives the bytes.
  for v in APK_BUILD_DATE APK_ARM64_BYTES APK_UNIVERSAL_BYTES; do
    [ -n "${!v:-}" ] || { echo "build.sh: KEEP_DOWNLOAD=1 needs $v (the published APKs' build date and content-length bytes)" >&2; exit 1; }
  done
else
  for f in app-arm64-v8a-release.apk app-universal-release.apk; do
    [ -f "$apkdir/$f" ] || { echo "build.sh: $apkdir/$f missing; run ./gradlew assembleRelease" >&2; exit 1; }
  done
  # Refuse stale APKs: the build's own metadata must carry the version this site claims to serve.
  grep -q "\"versionName\": \"$version\"" "$apkdir/output-metadata.json" ||
    { echo "build.sh: $apkdir/output-metadata.json is not version $version; rebuild" >&2; exit 1; }
fi
[ -f "$repo/web/vendor/models/silero_vad.onnx" ] ||
  { echo "build.sh: web/vendor/ is empty; run web/scripts/fetch_vendored_deps.sh" >&2; exit 1; }
for tool in pandoc rsync zstd brotli sha256sum; do
  command -v "$tool" >/dev/null || { echo "build.sh: $tool not installed" >&2; exit 1; }
done

rm -rf "$out"; mkdir -p "$out/icons" "$out/download" "$out/docs/rationale" "$out/social"
cp -p "$repo"/site/{index.html,de.html,impressum.html,site.css,robots.txt} "$out/"
cp -p "$repo"/web/icons/* "$out/icons/"
cp -p "$repo"/site/social/card-*.png "$out/social/"
cp -p "$repo"/docs/rationale/*.html "$out/docs/rationale/"

# --- /privacy from PRIVACY_POLICY.md ------------------------------------------------------------
# Drop the italic preamble (the paragraph in _..._ after the title: repo notes, not policy text).
python3 - "$repo/PRIVACY_POLICY.md" > "$out/privacy.body.md" <<'PY'
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
text = re.sub(r"(?ms)^(# [^\n]+\n)\s*\n_.*?_\s*\n", r"\1\n", text, count=1)
sys.stdout.write(text)
PY
{
  cat <<'HTML'
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Laberampel – Privacy Policy</title>
<meta name="description" content="How Laberampel handles data: no internet permission on Android, no audio written anywhere, no account, no server, no analytics. One consent-gated exception for remembered voices.">
<link rel="canonical" href="https://laberampel.de/privacy">
<!-- Generated by site/build.sh from PRIVACY_POLICY.md; edit that file, never this one. The
     sharing card below is the same one the other pages use (tools/render_social_card.py). -->
<meta property="og:type" content="website">
<meta property="og:site_name" content="Laberampel">
<meta property="og:locale" content="en_GB">
<meta property="og:locale:alternate" content="de_DE">
<meta property="og:url" content="https://laberampel.de/privacy">
<meta property="og:title" content="Laberampel – Privacy Policy">
<meta property="og:description" content="How Laberampel handles data: no internet permission on Android, no audio written anywhere, no account, no server, no analytics. One consent-gated exception for remembered voices.">
<meta property="og:image" content="https://laberampel.de/social/card-en.png">
<meta property="og:image:type" content="image/png">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="Laberampel: three bars of different lengths in orange, blue and green — three voices with very different shares of the talking time.">
<meta name="twitter:card" content="summary_large_image">
<link rel="stylesheet" href="site.css">
<link rel="icon" href="icons/icon.svg" type="image/svg+xml">
</head>
<body>
<header class="site">
  <img src="icons/icon.svg" alt="" width="44" height="44">
  <a class="name" href="./">Laberampel</a>
  <nav><a href="./">Home</a><a href="impressum">Impressum</a></nav>
</header>
<main class="doc">
HTML
  pandoc -f gfm -t html5 "$out/privacy.body.md"
  cat <<HTML
<p class="note">Applies to the Android app; the browser app at <a href="app/">/app/</a> has no "remember" feature and keeps nothing. Hosting of this website: <a href="impressum">Impressum</a> (German). Text as of app version $version.</p>
</main>
<footer class="site"><a href="./">Home</a><a href="impressum">Impressum</a></footer>
</body>
</html>
HTML
} > "$out/privacy.html"
rm "$out/privacy.body.md"

# --- /app/ ---------------------------------------------------------------------------------------
# This is a denylist, so anything added to web/ later ships unless someone remembers to add it
# here -- reports/ and scenarios/ (§44, 2026-10-03) were a deploy away from being published at
# /app/reports/ before the check below was written. Add new non-app directories here AND rely on
# the guard: the deployed app is HTML/CSS/JS/binaries, so a .md or .adoc in it is a working
# document that leaked, not a page.
rsync -a --exclude='test/' --exclude='scripts/' --exclude='package.json' --exclude='README.md' \
  --exclude='node_modules/' --exclude='.*' --exclude='reports/' --exclude='scenarios/' \
  "$repo/web/" "$out/app/"
# THIRD_PARTY_PROVENANCE.md is the exception and is meant to be here: site/impressum.html links
# it as the browser app's licence list, so it is a published page, not a leaked working document.
stray=$(find "$out/app" -type f \( -name '*.md' -o -name '*.adoc' \) \
  ! -name 'THIRD_PARTY_PROVENANCE.md' -printf '%P\n')
[ -z "$stray" ] || { echo "build.sh: working documents would be published under /app/:" >&2
  echo "$stray" | sed 's/^/  /' >&2
  echo "build.sh: exclude their directory in the rsync above, or move them out of web/" >&2; exit 1; }
# CACHE_VERSION = hash of every file the worker would cache, so the offline copy refreshes exactly
# when something changed (web/README.md: otherwise a manual bump per release).
apphash=$(cd "$out/app" && find . -type f ! -name sw.js -print0 | sort -z | xargs -0 sha256sum | sha256sum | cut -c1-12)
sed -i -E "s/^const CACHE_VERSION = '[^']+';/const CACHE_VERSION = 'laberampel-web-$apphash';/" "$out/app/sw.js"
grep -q "laberampel-web-$apphash" "$out/app/sw.js" || { echo "build.sh: CACHE_VERSION stamp failed" >&2; exit 1; }

# --- /download/ ----------------------------------------------------------------------------------
apk_arm64="laberampel-$version-arm64-v8a.apk"
apk_universal="laberampel-$version-universal.apk"
if [ -n "${KEEP_DOWNLOAD:-}" ]; then
  built=$APK_BUILD_DATE
  mb() { echo $(( ($1 + 524288) / 1048576 )); }
  mb_arm64=$(mb "$APK_ARM64_BYTES"); mb_universal=$(mb "$APK_UNIVERSAL_BYTES")
else
  cp -p "$apkdir/app-arm64-v8a-release.apk" "$out/download/$apk_arm64"
  cp -p "$apkdir/app-universal-release.apk" "$out/download/$apk_universal"
  (cd "$out/download" && sha256sum "$apk_arm64" "$apk_universal" > SHA256SUMS)
  mb() { echo $(( ($(stat -c %s "$1") + 524288) / 1048576 )); }
  # The page's "built" date describes the APKs that are *published*; APK_BUILD_DATE overrides.
  built=${APK_BUILD_DATE:-$(date -u -r "$apkdir/app-arm64-v8a-release.apk" +%Y-%m-%d)}
  mb_arm64=$(mb "$out/download/$apk_arm64"); mb_universal=$(mb "$out/download/$apk_universal")
fi
for page in index.html de.html; do
  sed -i -e "s|__VERSION__|$version|g" -e "s|__DATE__|$built|g" \
    -e "s|__APK_ARM64__|$apk_arm64|g" -e "s|__APK_UNIVERSAL__|$apk_universal|g" \
    -e "s|__APK_ARM64_MB__|$mb_arm64|g" \
    -e "s|__APK_UNIVERSAL_MB__|$mb_universal|g" "$out/$page"
  if grep -q '__[A-Z0-9_]*__' "$out/$page"; then echo "build.sh: unfilled placeholder in $page" >&2; exit 1; fi
done

# --- sharing cards (DEVELOPMENT_PLAN.md §45) -----------------------------------------------------
# Open Graph needs absolute URLs, so every page carries the domain in its own head -- exactly the
# kind of string that rots silently, because a stale card is something only a crawler ever sees.
# So: the pages that should have a card must have one, and every absolute og:/canonical URL in
# the tree must name SITE_DOMAIN and resolve to a file this build actually produced.
python3 - "$out" "$SITE_DOMAIN" <<'OGCHECK' || exit 1
import re, sys
from pathlib import Path
out, domain = Path(sys.argv[1]), sys.argv[2]
bad = []
for page in ('index.html', 'de.html', 'impressum.html', 'privacy.html',
             'docs/rationale/index.html', 'docs/rationale/de.html', 'app/index.html'):
    text = (out / page).read_text(encoding='utf-8')
    bad += [f'{page}: no {tag}' for tag in
            ('og:title', 'og:url', 'og:image', 'og:description', 'twitter:card') if tag not in text]
URL = re.compile(r'<(?:meta property="og:(?:url|image)" content|link rel="canonical" href'
                 r'|link rel="alternate" hreflang="[^"]+" href)="([^"]+)"')
def built_file(url):
    """The file in this tree that the server answers `url` with, or None."""
    path = url[len(f'https://{domain}/'):]
    if path == '' or path.endswith('/'):
        path += 'index.html'
    elif '.' not in path.rsplit('/', 1)[-1]:
        path += '.html'                     # Caddy serves /privacy from privacy.html
    return path if (out / path).is_file() else None
for f in sorted(out.rglob('*.html')):
    for url in URL.findall(f.read_text(encoding='utf-8')):
        rel = f.relative_to(out)
        if not url.startswith(f'https://{domain}/'):
            bad.append(f'{rel}: {url} is not on https://{domain} (site/site.env)')
        elif built_file(url) is None:
            bad.append(f'{rel}: {url} resolves to no file in this build')
# hreflang (DEVELOPMENT_PLAN.md §67). Crawlers ignore a set of language links unless every page
# in it carries the same set, itself included -- a one-sided link is silently worth nothing. So:
# a page that declares alternates must name its own canonical among them, and every page it names
# must declare the identical set.
ALT = re.compile(r'<link rel="alternate" hreflang="([^"]+)" href="([^"]+)"')
CANON = re.compile(r'<link rel="canonical" href="([^"]+)"')
alternates = {}
for f in sorted(out.rglob('*.html')):
    text = f.read_text(encoding='utf-8')
    found = ALT.findall(text)
    if found:
        alternates[str(f.relative_to(out))] = (dict(found), CANON.findall(text))
for rel, (alts, canon) in alternates.items():
    if 'x-default' not in alts:
        bad.append(f'{rel}: hreflang set has no x-default')
    if not canon or canon[0] not in alts.values():
        bad.append(f'{rel}: its canonical URL is not among its own hreflang links')
    for lang, url in alts.items():
        target = built_file(url) if url.startswith(f'https://{domain}/') else None
        if target is None:
            continue                            # already reported above
        if target not in alternates:
            bad.append(f'{rel}: hreflang {lang} names {url}, which declares no hreflang links')
        elif alternates[target][0] != alts:
            bad.append(f'{rel}: hreflang {lang} names {url}, whose own set of links differs')
# og:image:width/height are typed in each head; a card rendered at another size would be scaled
# or cropped by the crawler with nothing to say so. Read the real size out of the PNG's IHDR.
for card in sorted((out / 'social').glob('*.png')):
    head = card.read_bytes()[:24]
    w, h = int.from_bytes(head[16:20], 'big'), int.from_bytes(head[20:24], 'big')
    if (w, h) != (1200, 630):
        bad.append(f'social/{card.name} is {w}x{h}, but every page declares 1200x630')
for b in bad:
    print(f'build.sh: {b}', file=sys.stderr)
sys.exit(1 if bad else 0)
OGCHECK

# --- sitemap (DEVELOPMENT_PLAN.md §66) -----------------------------------------------------------
# One <url> per canonical URL the built pages declare, so the sitemap cannot name a page that does
# not exist or miss one that does: the check above has just held every canonical against
# SITE_DOMAIN and against a file in this tree. A copy of a page (app/rationale/, app/privacy.html)
# either points its canonical at the original or has none, and so does not appear twice. No
# <lastmod>: a build knows when it ran, not when a page's content last changed, and a date that is
# wrong is worse than none. robots.txt gets its Sitemap line here, not in site/robots.txt, because
# the line carries the domain and site.env is the one place that names it.
python3 - "$out" "$SITE_DOMAIN" <<'SITEMAP' || exit 1
import re, sys
from pathlib import Path
from xml.sax.saxutils import escape
out, domain = Path(sys.argv[1]), sys.argv[2]
CANONICAL = re.compile(r'<link rel="canonical" href="([^"]+)"')
urls, missing = set(), []
for f in sorted(out.rglob('*.html')):
    found = CANONICAL.findall(f.read_text(encoding='utf-8'))
    urls.update(found)
    if not found and str(f.relative_to(out)) in (
            'index.html', 'de.html', 'impressum.html', 'privacy.html',
            'docs/rationale/index.html', 'docs/rationale/de.html', 'app/index.html'):
        missing.append(str(f.relative_to(out)))
for page in missing:
    print(f'build.sh: {page} has no canonical URL, so the sitemap would miss it', file=sys.stderr)
if missing or not urls:
    sys.exit(1)
lines = ['<?xml version="1.0" encoding="UTF-8"?>',
         '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">']
lines += [f'  <url><loc>{escape(u)}</loc></url>' for u in sorted(urls)]
lines.append('</urlset>')
(out / 'sitemap.xml').write_text('\n'.join(lines) + '\n', encoding='utf-8')
robots = out / 'robots.txt'
text = robots.read_text(encoding='utf-8')
if 'Sitemap:' in text:
    print('build.sh: site/robots.txt already has a Sitemap line; this step writes it', file=sys.stderr)
    sys.exit(1)
robots.write_text(text.rstrip('\n') + f'\n\nSitemap: https://{domain}/sitemap.xml\n', encoding='utf-8')
SITEMAP

# --- precompress (Caddy: file_server precompressed br zstd gzip) ---------------------------------
find "$out" -type f \( -name '*.html' -o -name '*.css' -o -name '*.js' -o -name '*.mjs' -o -name '*.json' \
  -o -name '*.svg' -o -name '*.txt' -o -name '*.md' -o -name '*.webmanifest' -o -name '*.wasm' \
  -o -name '*.xml' \) -print0 |
  xargs -0 -r -P "$(nproc)" -I{} sh -c '
    brotli -kf "$1"
    zstd -q -kf -19 "$1"
    gzip -kf -9 "$1"' _ {}

echo "build.sh: $out -- version $version, app cache laberampel-web-$apphash, $(find "$out" -type f | wc -l) files, $(du -sh "$out" | cut -f1)"
