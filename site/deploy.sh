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
set -euo pipefail
cd "$(dirname "$0")"
. ./site.env
VPS_HOST=${VPS_HOST:?site.env: VPS_HOST missing}
VPS_WWW=${VPS_WWW:-/srv/laberampel/www}

out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
./build.sh "$out"
echo "deploy.sh: https://$SITE_DOMAIN <- $VPS_HOST:$VPS_WWW"
rsync -a --delete --info=stats1 ${DRY_RUN:+--dry-run} "$out/" "$VPS_HOST:$VPS_WWW/" |
  grep -E 'Number of (regular files transferred|deleted)|Total transferred'
