#!/usr/bin/env bash
# Copies the rationale page (DEVELOPMENT_PLAN.md §34.7) from docs/rationale/ into the app's assets,
# where RationaleActivity shows it offline in a locked-down WebView. Run after editing the page.
set -euo pipefail
repo="$(cd "$(dirname "$0")/../.." && pwd)"
src="$repo/docs/rationale"
dst="$repo/app/src/main/assets/rationale"
[ -f "$src/index.html" ] || { echo "no $src/index.html; nothing copied" >&2; exit 1; }
mkdir -p "$dst"
cp "$src/index.html" "$dst/index.html"
[ -f "$src/de.html" ] && cp "$src/de.html" "$dst/de.html"
# The page must stay static: no scripts, no external resources (the WebView blocks them anyway).
# <meta property="og:..."> and <link rel="canonical"> name absolute URLs by definition (§45);
# no renderer ever fetches them, so they are not external *resources*. Everything else is.
if grep -qiE '<script|https?://' <<<"$(grep -vhiE '<(meta property="og:|link rel="(canonical|alternate)")' "$dst"/*.html)"; then
  echo "warning: the rationale page references scripts or external URLs; the WebView will block them" >&2
fi
echo "copied to $dst"
