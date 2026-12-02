#!/usr/bin/env bash
# Run by run-pair.py once the guest has joined (CASE_OUT is the case's evidence folder): a 440 Hz tone into the host's
# microphone while the guest's speaker is recorded, then 660 Hz into the guest's microphone while the host's speaker is
# recorded, each 15 s; a 6 s recording of the guest's speaker with no tone first is the control.
set -u
cd "$(dirname "$0")"
O="$CASE_OUT/voice"; mkdir -p "$O"
sleep "${VOICE_SETTLE:-20}"                       # Simple Voice Chat connects its UDP channel after the join
./audio-rig.sh record guest 6 "$O/control-guest-hears-nothing.wav"
./audio-rig.sh tone host 440 24 & T=$!
sleep 4; ./audio-rig.sh record guest 15 "$O/host-to-guest-440.wav"; wait $T
sleep 2
./audio-rig.sh tone guest 660 24 & T=$!
sleep 4; ./audio-rig.sh record host 15 "$O/guest-to-host-660.wav"; wait $T
{ python3 tone-detect.py "$O/control-guest-hears-nothing.wav" --freq 440
  python3 tone-detect.py "$O/host-to-guest-440.wav" --freq 440
  python3 tone-detect.py "$O/guest-to-host-660.wav" --freq 660; } > "$O/tones.jsonl" 2>&1
echo done > "$O/done"
