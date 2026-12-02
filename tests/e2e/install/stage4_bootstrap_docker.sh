#!/usr/bin/env bash
# Stage 4: the one-line bootstrap (bootstrap/install.sh) on a clean Debian with NO python3, in Docker.
#
#   tests/e2e/install/stage4_bootstrap_docker.sh            (E2E_WORK: scratch folder; default tests/e2e/install/out)
#
# 1. Builds a release with tools/release-bundle.py (tag friends-v0) into $E2E_WORK/stage4/release and serves it on
#    127.0.0.1 (python3 -m http.server).
# 2. In a clean image with no python3 (E2E_IMAGE, default ubuntu:24.04; debian:bookworm-slim when its package mirror
#    is reachable from the test machine -- it was not from the cloud VM this was written on), host network: installs only curl and ca-certificates (the bootstrap needs
#    curl; a slim image has none), then runs the player's command form,
#      curl -fsSL http://127.0.0.1:<port>/install.sh | MODDY_FRIENDS_ZIP=<the served zip> sh -s -- <args>
#    MODDY_FRIENDS_ZIP is the bootstrap's own test hook (no release exists to download from); the zip's sha256 stamped
#    into install.sh still decides. The portable Python is the REAL pinned download from GitHub, checked by its sha256.
#    Runs: `--help`, `join <code> --dry-run`, and a corrupted-zip refusal.
# Test-environment adaptations, not the player's path: --network host, the egress proxy's variables, and its CA
# (CCR_CA, default /root/.ccr/ca-bundle.crt) mounted as SSL_CERT_FILE / CURL_CA_BUNDLE. The image comes from
# mirror.gcr.io when Docker Hub refuses (rate limit).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${E2E_WORK:-$HERE/out}
OUT=$WORK/stage4
CA=${CCR_CA:-/root/.ccr/ca-bundle.crt}
rm -rf "$OUT"; mkdir -p "$OUT/release" "$OUT/bad"
python3 "$ROOT/tools/release-bundle.py" --out "$OUT/release" --tag friends-v0 >"$OUT/release.log"
cp "$OUT/release/install.sh" "$OUT/bad/install.sh"
printf 'not the release' >"$OUT/bad/moddy-friends.zip"

IMG=${E2E_IMAGE:-ubuntu:24.04}
docker image inspect "$IMG" >/dev/null 2>&1 || docker pull -q "$IMG" >/dev/null 2>&1 || {
  docker pull -q "mirror.gcr.io/library/$IMG" >/dev/null && docker tag "mirror.gcr.io/library/$IMG" "$IMG"; }

PORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
python3 -m http.server "$PORT" --bind 127.0.0.1 --directory "$OUT" >"$OUT/http.log" 2>&1 &
SRV=$!
trap 'kill $SRV 2>/dev/null || true' EXIT
sleep 1

CODE=$(cd "$ROOT" && python3 -c "
import sys; sys.path.insert(0, 'tests/e2e/install'); import e2e_common as E
print(E.invitation(E.load_bundle(), '1.21.8'))")
REL=http://127.0.0.1:$PORT/release
PROXY=${HTTPS_PROXY:-${https_proxy:-}}
cat >"$OUT/inside.sh" <<EOF
set -u
echo "== clean machine: \$(. /etc/os-release; echo \$PRETTY_NAME); python3: \$(command -v python3 || echo none)"
apt-get update -qq >/dev/null && apt-get install -y -qq --no-install-recommends curl ca-certificates >/dev/null
echo "== curl | sh -s -- --help"
curl -fsSL $REL/install.sh | MODDY_FRIENDS_ZIP=$REL/moddy-friends.zip sh -s -- --help; echo "rc=\$?"
echo "== curl | sh -s -- join <code> --dry-run"
curl -fsSL $REL/install.sh | MODDY_FRIENDS_ZIP=$REL/moddy-friends.zip sh -s -- join $CODE --dry-run --minecraft-dir /tmp/mc; echo "rc=\$?"
echo "== left behind: \$(ls /tmp | grep -c moddy-friends-python || true) temp python dirs; installer: \$(ls ~/.moddy-friends/installer)"
echo "== a zip whose sha256 is not the stamped one"
rm -rf ~/.moddy-friends
curl -fsSL http://127.0.0.1:$PORT/bad/install.sh | MODDY_FRIENDS_ZIP=http://127.0.0.1:$PORT/bad/moddy-friends.zip sh -s -- --help; echo "rc=\$?"
echo "== python3 still absent: \$(command -v python3 || echo none)"
EOF
docker run --rm --network host -v "$OUT/inside.sh:/inside.sh:ro" -v "$CA:/e2e-ca.crt:ro" \
  -e HTTPS_PROXY="$PROXY" -e https_proxy="$PROXY"   -e NO_PROXY=127.0.0.1,localhost -e no_proxy=127.0.0.1,localhost \
  -e SSL_CERT_FILE=/e2e-ca.crt -e CURL_CA_BUNDLE=/e2e-ca.crt \
  "$IMG" sh /inside.sh 2>&1 | tee "$OUT/run.log"
