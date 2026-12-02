#!/usr/bin/env bash
# A PulseAudio server for two test clients, with no sound card: four null sinks.
#   host_out, guest_out      what each game PLAYS (record a sink's .monitor to hear it)
#   host_mic, guest_mic      what each game HEARS: its microphone is the sink's .monitor; play a tone into the sink
# The socket is a file ($LAN_PULSE_DIR/native), so a client in another network namespace reaches it too.
#   ./audio-rig.sh up | down | env host|guest | tone host|guest FREQ SECONDS | record host|guest SECONDS OUT.wav
set -eu
DIR=${LAN_PULSE_DIR:-/tmp/mclan-pulse}
export PULSE_SERVER="unix:$DIR/native"
case "${1:-}" in
  up)
    mkdir -p "$DIR"
    if ! pactl info >/dev/null 2>&1; then
      cat > "$DIR/default.pa" <<PA
load-module module-native-protocol-unix auth-anonymous=1 socket=$DIR/native
load-module module-null-sink sink_name=host_out sink_properties=device.description=host_out
load-module module-null-sink sink_name=guest_out sink_properties=device.description=guest_out
load-module module-null-sink sink_name=host_mic sink_properties=device.description=host_mic
load-module module-null-sink sink_name=guest_mic sink_properties=device.description=guest_mic
PA
      HOME="$DIR" pulseaudio --daemonize=yes --exit-idle-time=-1 -n -F "$DIR/default.pa" \
        --log-target="file:$DIR/pulse.log" 2>/dev/null || true
      for _ in 1 2 3 4 5 6 7 8 9 10; do pactl info >/dev/null 2>&1 && break; sleep 0.5; done
    fi
    pactl info | grep -E "Server Name|Server Version"
    pactl list short sinks;;
  down)
    pactl exit 2>/dev/null || pkill -f "pulseaudio.*$DIR" || true;;
  env)   # the environment a client needs: its default sink and source
    r=${2:?host|guest}; echo "PULSE_SERVER=$PULSE_SERVER,PULSE_SINK=${r}_out,PULSE_SOURCE=${r}_mic.monitor";;
  tone)  # a sine into ROLE's microphone
    r=${2:?}; f=${3:-440}; s=${4:-30}
    ffmpeg -loglevel error -re -f lavfi -i "sine=frequency=$f:sample_rate=48000:duration=$s" -ac 1 \
      -f pulse -device "${r}_mic" "tone-$r";;
  record)  # what ROLE's game played
    r=${2:?}; s=${3:-15}; o=${4:?}
    ffmpeg -loglevel error -y -f pulse -i "${r}_out.monitor" -t "$s" -ac 1 -ar 48000 "$o";;
  *) echo "usage: $0 up|down|env ROLE|tone ROLE FREQ SECS|record ROLE SECS OUT.wav" >&2; exit 2;;
esac
