#!/usr/bin/env bash
# Builds the site (site/build.sh) into a temporary directory and rsyncs it to the server's
# docroot, which the infrastructure repo (~/files/work/server, role laberampel) owns: Caddy,
# the domain, the headers and the certificate live there, this script only delivers files.
# Same shape as bubatzpipe's deploy/bin/deploy_vps.sh.
#
# Environment (defaults from site/site.env):
#   VPS_HOST   admin@<server>   (key via ~/.ssh/config)
#   VPS_WWW    /srv/laberampel/www
#   DRY_RUN=1  show what rsync would do, upload nothing
#   DOWNLOAD_VERSION=<v>  passed through to build.sh: describe the published release rather
#              than the source tree's version. Needed for a pages-only deploy between releases.
#   KEEP_DOWNLOAD=1  leave the server's /download/ exactly as it is (§38.5). Use whenever the
#              local release build is not the one already published: build.sh would otherwise
#              copy different bytes under the same laberampel-<version>-*.apk names and rewrite
#              SHA256SUMS, which is the one thing the landing page asks people to verify against.
#              Pair it with APK_BUILD_DATE=<the published build's date> so the page keeps saying
#              when the *published* APKs were built.
#              With KEEP_DOWNLOAD=1 build.sh also needs APK_ARM64_BYTES and APK_UNIVERSAL_BYTES
#              (the published APKs' content-length; the page's MB figures come from them, §73). rsync's --delete does not remove excluded
#              paths, so the server-side files survive untouched.
set -euo pipefail
cd "$(dirname "$0")"
[ -f ./site.env ] || { echo "deploy.sh: site/site.env missing; copy site.env.example and name your host" >&2; exit 1; }
# shellcheck source=site/site.env.example
. ./site.env
VPS_HOST=${VPS_HOST:?site.env: VPS_HOST missing}
VPS_WWW=${VPS_WWW:-/srv/laberampel/www}

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
./build.sh "$out"
echo "deploy.sh: https://$SITE_DOMAIN <- $VPS_HOST:$VPS_WWW"
# The summary is filtered for readability, but `set -o pipefail` used to let a non-matching
# grep fail the whole script while the upload had in fact succeeded (seen 2026-09-24: this
# rsync's --info=stats1 does not print the "Number of ..." lines at all). Keep rsync's own
# status, and itemise so the summary says which files moved rather than only how many bytes.
set +o pipefail
# --chmod: die Rechte des Servers gehoeren dem Server. Ohne das traegt `rsync -a` die des
# lokalen Bauverzeichnisses hinueber (umask 002 -> 0775), und /srv/laberampel/www schwankt
# zwischen jedem Deploy (0775) und jedem `make site` im Infra-Repo (0755).
# Gesehen am 2026-09-25 im Probelauf dort. Verzeichnisse 755, Dateien 644 -- Caddy liest nur.
# Ohne --no-perms, das hier erst dazustand: --chmod greift nur bei tatsaechlich uebertragenen
# Dateien, und --no-perms verbietet rsync zusaetzlich, die Rechte uebersprungener Dateien
# anzufassen -- ein Deploy ohne Inhaltsaenderung hat also gar nichts geradegezogen (gemessen
# am 2026-09-25: danach immer noch 133 Dateien 664, 14 Verzeichnisse 775). Mit -p aus -a
# vergleicht rsync die Rechte auch unveraenderter Dateien, --chmod bestimmt den Sollwert.
rsync -av --chmod=D755,F644 --delete --itemize-changes ${DRY_RUN:+--dry-run} \
  ${KEEP_DOWNLOAD:+--exclude=/download/***} "$out/" "$VPS_HOST:$VPS_WWW/" > "$out.log" 2>&1
status=$?
set -o pipefail
grep -E '^[<>ch.*]' "$out.log" | grep -vE '^\.' | sed 's/^/  /' || true
echo "deploy.sh: $(grep -cE '^[<>ch]' "$out.log" || true) file(s) changed, rsync exit $status"
rm -f "$out.log"
[ $status -eq 0 ] || exit $status
