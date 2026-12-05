#!/usr/bin/env bash
# Stage 4, PowerShell: bootstrap/install.ps1 run by PowerShell 7 ON LINUX, as far as it goes, in the player's form
#   & ([scriptblock]::Create((irm <release>/install.ps1))) <args>
# against a release built by tools/release-bundle.py and served on 127.0.0.1 (MODDY_FRIENDS_JAR, the bootstrap's test
# hook, points it at the served jar; the stamped sha256 still decides). Records where Windows-only assumptions stop it.
#
#   PWSH=/path/to/pwsh tests/e2e/install/stage4_bootstrap_pwsh.sh   (default: pwsh on PATH; E2E_WORK as stage 4)
#
# Arms:
#   A. as a player would, on Linux: no LOCALAPPDATA (Windows always sets it);
#   B. LOCALAPPDATA set to a scratch folder, a Java 21+ on PATH or in JAVA_HOME: --help and join --dry-run;
#   C. LOCALAPPDATA set, NO Java: the one line (play Minecraft once, then paste again), for a command too.
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${E2E_WORK:-$HERE/out}
OUT=$WORK/stage4-pwsh
PWSH=${PWSH:-$(command -v pwsh)}
[ -x "$PWSH" ] || { echo "no pwsh: set PWSH" >&2; exit 2; }
rm -rf "$OUT"; mkdir -p "$OUT/release"
(cd "$ROOT" && java java/Build.java jar >"$OUT/build.log")
python3 "$ROOT/tools/release-bundle.py" --out "$OUT/release" --tag friends-v0 --jar "$ROOT/java/build/moddy-friends.jar" \
  >"$OUT/release.log"
PORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
python3 -m http.server "$PORT" --bind 127.0.0.1 --directory "$OUT/release" >"$OUT/http.log" 2>&1 &
SRV=$!
trap 'kill $SRV 2>/dev/null || true' EXIT
sleep 1
REL=http://127.0.0.1:$PORT
CODE=$(cd "$ROOT" && python3 -c "
import sys; sys.path.insert(0, 'tests/e2e/install'); import e2e_common as E
print(E.invitation(E.load_bundle(), '1.21.8'))")
PSCMD="& ([scriptblock]::Create((irm $REL/install.ps1)))"
export MODDY_FRIENDS_JAR=$REL/moddy-friends.jar NO_PROXY=127.0.0.1,localhost no_proxy=127.0.0.1,localhost
run() {  # name, env..., -- pwsh args
  local name=$1; shift
  echo "== $name"
  env "$@" "$PWSH" -NoLogo -NoProfile -NonInteractive -Command "\$global:LASTEXITCODE=0; $PSCMD ${ARGS}; exit \$LASTEXITCODE" \
    >"$OUT/$name.log" 2>&1
  echo "rc=$?"
  sed 's/^/   /' "$OUT/$name.log" | head -${LINES_:-25}
}
ARGS="--help" run A-no-localappdata -u LOCALAPPDATA
ARGS="--help" run B-help LOCALAPPDATA="$OUT/localappdata"
ARGS="join $CODE --dry-run --minecraft-dir $OUT/mc" run B-join-dry-run LOCALAPPDATA="$OUT/localappdata"
ARGS="join $CODE --dry-run" run C-no-java -u JAVA_HOME LOCALAPPDATA="$OUT/localappdata-c" PATH="$(dirname "$PWSH")"
