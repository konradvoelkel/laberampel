#!/usr/bin/env bash
# Copies the rationale page (DEVELOPMENT_PLAN.md §34.7) from docs/rationale/ into web/rationale/,
# so the browser app's own "Why share and turns?" link resolves when web/ is served standalone
# (python3 -m http.server from web/, as web/README.md's "Run it" section does) and not only when
# assembled into the full site by site/build.sh. Run after editing the page.
set -euo pipefail
repo="$(cd "$(dirname "$0")/../.." && pwd)"
src="$repo/docs/rationale"
dst="$repo/web/rationale"
[ -f "$src/index.html" ] || { echo "no $src/index.html; nothing copied" >&2; exit 1; }
mkdir -p "$dst"
cp "$src/index.html" "$dst/index.html"
[ -f "$src/de.html" ] && cp "$src/de.html" "$dst/de.html"
# The page must stay static: the app's CSP (web/index.html) is default-src 'self', so any script
# or external resource on this page would be blocked when it's opened from within the app.
# <meta property="og:..."> and <link rel="canonical"> name absolute URLs by definition (§45);
# no renderer ever fetches them, so they are not external *resources*. Everything else is.
if grep -qiE '<script|https?://' <<<"$(grep -vhiE '<(meta property="og:|link rel="(canonical|alternate)")' "$dst"/*.html)"; then
  echo "warning: the rationale page references scripts or external URLs; the CSP will block them" >&2
fi
echo "copied to $dst"
