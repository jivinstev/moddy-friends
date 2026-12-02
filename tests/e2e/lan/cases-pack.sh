#!/usr/bin/env bash
# Test 1: Moddy's item pack on a LAN world, before (1.0.17 release) and after (main with core PR #281).
# Needs: lan-net.sh up, the jars in $LAN_E2E_HOME/jars (README.md, "Setup"). Each case takes ~3 minutes.
#   ./cases-pack.sh [i ii iii iv iii-neo iv-neo]
set -eu
cd "$(dirname "$0")"
BEFORE=${MODDY_BEFORE_JAR:-moddy-1.0.17-release.jar}
AFTER=${MODDY_AFTER_JAR:-moddy-main.jar}
run() { flock /tmp/mc-client.lock python3 run-pair.py --host-script playtests/host-lan-watch.playtest \
          --hold 55 --shots 8,25,50 --guest-actions "12:click:484,417" "$@"; }   # 484,417: the pack prompt's Proceed
for c in ${*:-i ii iii iv}; do
  case "$c" in
    i)      run --case pack-i-both-before    --host-mods "$BEFORE" --guest-mods "$BEFORE";;
    ii)     run --case pack-ii-both-after    --host-mods "$AFTER"  --guest-mods "$AFTER";;
    iii)    run --case pack-iii-after-vanilla --host-mods "$AFTER" --guest-vanilla;;
    iv)     run --case pack-iv-before-vanilla --host-mods "$BEFORE" --guest-vanilla;;
    iii-neo) run --case pack-iii-after-stockneo --host-mods "$AFTER";;
    iv-neo)  run --case pack-iv-before-stockneo --host-mods "$BEFORE";;
    *) echo "unknown case $c" >&2; exit 2;;
  esac
done
