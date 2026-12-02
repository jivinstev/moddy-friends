#!/usr/bin/env bash
# Test 2: Simple Voice Chat over the LAN, both directions, with a tone and a recording (audio-rig.sh up first).
set -eu
cd "$(dirname "$0")"
SVC=${SVC_JAR:-voicechat-neoforge-1.21.8-2.6.22.jar}
flock /tmp/mc-client.lock python3 run-pair.py --case voice-svc --host-script playtests/host-lan-hold.playtest \
  --host-mods "$SVC" --guest-mods "$SVC" --extra-host voice/host --extra-guest voice/guest \
  --host-env "$(./audio-rig.sh env host)" --guest-env "$(./audio-rig.sh env guest)" \
  --on-joined "./voice-measure.sh" --hold 100 --shots 10,60,95
cat "${LAN_E2E_OUT:-$HOME/lan-e2e/out}/voice-svc/voice/tones.jsonl"
