#!/usr/bin/env bash
# Test 4: Essential 1.5.2 on both clients, no Microsoft login: does the game start and join over the LAN, and what does
# Essential show or log? The guest gets the machine's proxy (--guest-egress) because Essential downloads its own code
# and talks to its services at start.
set -eu
cd "$(dirname "$0")"
ESS=${ESSENTIAL_JAR:-Essential_1-5-2_neoforge_1-21-8.jar}
flock /tmp/mc-client.lock python3 run-pair.py --case essential-offline --host-script playtests/host-lan-hold.playtest \
  --host-mods "$ESS" --guest-mods "$ESS" --guest-egress --guest-timeout 600 --hold 90 --shots 5,20,45,85
