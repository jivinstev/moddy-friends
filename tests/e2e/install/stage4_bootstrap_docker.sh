#!/usr/bin/env bash
# Stage 4: the one-line bootstrap (bootstrap/install.sh) on clean machines, in Docker.
#
#   tests/e2e/install/stage4_bootstrap_docker.sh            (E2E_WORK: scratch folder; default tests/e2e/install/out)
#
# 1. Builds the jar (java java/Build.java jar) and a release with tools/release-bundle.py (tag friends-v0) into
#    $E2E_WORK/stage4/release, plus a copy whose jar is not the stamped one, and serves both on 127.0.0.1.
# 2. In a clean image with NO Java (E2E_IMAGE, default ubuntu:24.04), host network, curl and ca-certificates only:
#      curl -fsSL http://127.0.0.1:<port>/install.sh | sh -s -- <args>
#    with no arguments, `--help` and `join <code> --dry-run`: each prints the one line (play Minecraft once, then paste
#    again), exits 1 and downloads nothing.
# 3. In a clean image WITH a Java 21 (E2E_JAVA_IMAGE, default eclipse-temurin:21-jre), the same command form with
#    MODDY_FRIENDS_JAR (the bootstrap's test hook; the sha256 stamped into install.sh still decides) pointing at the
#    served jar: `--help` and `join <code> --dry-run` run the jar; a jar whose sha256 is not the stamped one is refused.
# Test-environment adaptations, not the player's path: --network host, the egress proxy's variables, and its CA
# (CCR_CA, default /root/.ccr/ca-bundle.crt) mounted as SSL_CERT_FILE / CURL_CA_BUNDLE. Images come from
# mirror.gcr.io when Docker Hub refuses (rate limit).
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${E2E_WORK:-$HERE/out}
OUT=$WORK/stage4
CA=${CCR_CA:-/root/.ccr/ca-bundle.crt}
rm -rf "$OUT"; mkdir -p "$OUT/release" "$OUT/bad"
(cd "$ROOT" && java java/Build.java jar >"$OUT/build.log")
python3 "$ROOT/tools/release-bundle.py" --out "$OUT/release" --tag friends-v0 --jar "$ROOT/java/build/moddy-friends.jar" \
  >"$OUT/release.log"
cp "$OUT/release/install.sh" "$OUT/bad/install.sh"
printf 'PK not the release' >"$OUT/bad/moddy-friends.jar"

pull() {
  docker image inspect "$1" >/dev/null 2>&1 || docker pull -q "$1" >/dev/null 2>&1 || {
    docker pull -q "mirror.gcr.io/library/$1" >/dev/null && docker tag "mirror.gcr.io/library/$1" "$1"; }
}
IMG=${E2E_IMAGE:-ubuntu:24.04}
JIMG=${E2E_JAVA_IMAGE:-eclipse-temurin:21-jre}
pull "$IMG"; pull "$JIMG"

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
cat >"$OUT/nojava.sh" <<EOF
set -u
echo "== clean machine: \$(. /etc/os-release; echo \$PRETTY_NAME); java: \$(command -v java || echo none)"
apt-get update -qq >/dev/null && apt-get install -y -qq --no-install-recommends curl ca-certificates >/dev/null
for args in "" "--help" "join $CODE --dry-run --minecraft-dir /tmp/mc"; do
  echo "== curl | sh -s -- \$args"
  curl -fsSL $REL/install.sh | sh -s -- \$args; echo "rc=\$?"
done
echo "== downloaded: \$(ls ~/.moddy-friends 2>/dev/null || echo nothing)"
EOF
cat >"$OUT/java.sh" <<EOF
set -u
echo "== clean machine: \$(. /etc/os-release; echo \$PRETTY_NAME); java: \$(command -v java || echo none)"
command -v curl >/dev/null || { apt-get update -qq >/dev/null && apt-get install -y -qq --no-install-recommends curl ca-certificates >/dev/null; }
echo "== curl | sh -s -- --help"
curl -fsSL $REL/install.sh | MODDY_FRIENDS_JAR=$REL/moddy-friends.jar sh -s -- --help; echo "rc=\$?"
echo "== curl | sh -s -- join <code> --dry-run"
curl -fsSL $REL/install.sh | MODDY_FRIENDS_JAR=$REL/moddy-friends.jar sh -s -- join $CODE --dry-run --minecraft-dir /tmp/mc; echo "rc=\$?"
echo "== installer: \$(ls ~/.moddy-friends/installer/*)"
echo "== a jar whose sha256 is not the stamped one"
rm -rf ~/.moddy-friends
curl -fsSL http://127.0.0.1:$PORT/bad/install.sh | MODDY_FRIENDS_JAR=http://127.0.0.1:$PORT/bad/moddy-friends.jar sh -s -- --help; echo "rc=\$?"
EOF
for arm in "nojava $IMG" "java $JIMG"; do
  set -- $arm
  docker run --rm --network host -v "$OUT/$1.sh:/inside.sh:ro" -v "$CA:/e2e-ca.crt:ro" \
    -e HTTPS_PROXY="$PROXY" -e https_proxy="$PROXY" -e NO_PROXY=127.0.0.1,localhost -e no_proxy=127.0.0.1,localhost \
    -e SSL_CERT_FILE=/e2e-ca.crt -e CURL_CA_BUNDLE=/e2e-ca.crt \
    "$2" sh /inside.sh 2>&1 | tee "$OUT/$1.log"
done
