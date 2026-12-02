#!/usr/bin/env bash
# Test 3: AutoModpack 5.0.0-rc.7 on a LAN world. The host also has one client-side mod (Mouse Tweaks); the guest has
# only AutoModpack. The timeline is in TIMELINE below (seconds after the host opened to LAN); the prompts' button
# positions were read off screenshots at 1280x720 and are what changes first if AutoModpack's screens change.
# While it runs, `echo 'click:640,400' >> $LAN_E2E_OUT/automodpack/control` drives the guest by hand (see run-pair.py).
set -eu
cd "$(dirname "$0")"
AMP=${AUTOMODPACK_JAR:-automodpack-5.0.0-rc.7.jar}
EXTRA=${EXTRA_MOD_JAR:-MouseTweaks-neoforge-mc1.21.6-2.28.jar}
# Each client gets its own AutoModpack data root: by default both would share ~/.local/share/automodpack (one machine,
# one user), and the guest would find the host's objects there instead of downloading them.
XDG=${LAN_E2E_HOME:-$HOME/lan-e2e}/xdg
rm -rf "$XDG"; mkdir -p "$XDG/host" "$XDG/guest"
TIMELINE=${AMP_TIMELINE:-"0:guest-launch"}
flock /tmp/mc-client.lock python3 run-pair.py --case automodpack --host-script playtests/host-lan-automodpack.playtest \
  --host-mods "$AMP,$EXTRA" --guest-mods "$AMP" --guest-egress \
  --host-env "XDG_DATA_HOME=$XDG/host" --guest-env "XDG_DATA_HOME=$XDG/guest" --timeline "$TIMELINE" --shot-every 10 --hold ${AMP_HOLD:-1500}
