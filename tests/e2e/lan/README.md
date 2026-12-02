# Two clients on one LAN, inside one Linux machine

A host client opens a world to LAN and a guest client joins it, each a real Minecraft 1.21.8 (NeoForge 21.8.57, or
vanilla for the guest) on its own Xvfb display. The guest runs in its own network namespace (`lan-net.sh`), so its
`127.0.0.1` is its own and the host is `10.99.0.1`, as on two computers. Not part of `python3 -m unittest`; run by hand
on a Linux machine as root (namespaces). **One pair at a time:** every case holds `flock /tmp/mc-client.lock`.

The test clients have no Microsoft account. `fake-session.py` stands in for Mojang's session service for these two test
clients only (a LAN world runs in online mode); nothing here signs anybody in.

## Setup

- `$LAN_E2E_HOME` (default `~/lan-e2e`): `minecraft/` holds a 1.21.8 + NeoForge 21.8.57 install made by
  mc-mod-version-upgrade's `tools/real-install.py` (its launch code is imported from `$MMVU_DIR`, not copied);
  `jars/` holds every jar a case names, plus the Gate C carrier `gatec-carrier-1.21.8.jar` (the host's playtest runner).
  Jars are downloaded or built by the tester and never committed.
- Packages: `Xvfb`, `xdotool`, ImageMagick (`import`), `iproute2`, `tcpdump`; for voice also `pulseaudio`, `ffmpeg`
  and Python's `numpy`.
- `./lan-net.sh up` (recreates a namespace a restart left stale); `./audio-rig.sh up` for the voice case.
- Evidence goes to `$LAN_E2E_OUT` (default `$LAN_E2E_HOME/out`), one folder per case: both logs, screenshots,
  `result.json`.

| script | case |
|---|---|
| `cases-pack.sh [i ii iii iv iii-neo iv-neo]` | Moddy's item pack on a LAN world, a release before the LAN fix against a build after it; `pack-table.py` prints the table. |
| `cases-voice.sh` | Simple Voice Chat both ways: a tone into one client's microphone (a PulseAudio null sink), the other client's speaker recorded, the tone found by FFT (`tone-detect.py`); `voice-measure.sh` is the sequence. |
| `cases-automodpack.sh` | AutoModpack 5.0.0-rc.7: the host generates and hosts a pack with one extra mod; the guest is driven through its screens by hand (`run-pair.py --timeline` and the case's `control` file). Each client gets its own AutoModpack data root (`XDG_DATA_HOME`), or the guest would find the host's objects on disk. |
| `cases-essential.sh` | Essential 1.5.2 on both clients with no Microsoft login. |

`egress-bridge.py` gives the guest the machine's HTTPS proxy (AutoModpack's and Essential's own lookups) and logs the
host:port of each `CONNECT`, which is where the guest went on the internet. Capture the LAN with
`tcpdump -i mclanh0 -w FILE.pcap` while a case runs to see every connection the guest opens to the host.

## What the first full run found (2026-12-02)

**Pack (Moddy 1.0.17 release "before", a `main` build "after").** Before: the pack was offered at
`http://127.0.0.1:<port>/…`; a guest's download failed, and a vanilla guest held a missing-texture watch. After: the
host moved the pack to its LAN address (`item pack moved from 127.0.0.1 to http://10.99.0.1:<port>/… (bind 0.0.0.0)`),
the vanilla guest downloaded it and held the real watch. A guest with Moddy installed was offered no pack after the fix
(it needs none) and showed the right art either way. A NeoForge guest without Moddy is refused by any Moddy host
(registry sync: "unknown keys: moddingfromamod:…"), which is expected: the friend installer always installs Moddy.

**Voice.** Both directions carried the tone (UDP on the game port, 25565): host to guest 440 Hz, 124 dB over the
floor, 30 of 30 half-second windows; guest to host 660 Hz, 70 dB, 29 of 29; the silent control 0 of 11.

**AutoModpack.** Screens, in order: certificate verification (paste the host's fingerprint, or Skip), the pack summary
with a risk box that unlocks after a few seconds, then "Restart the game to play" whose button closes the game (it does
not start it again). The guest's own `mods/` is untouched (the pack lives under `automodpack/`). On the next start the
pack is applied before the game loads, and a removal on the host is applied at that point with no prompt and no
restart. On the wire every AutoModpack transfer is a second TCP connection to the Minecraft port itself (a Minecraft
handshake whose host ends in `\0FML3\0`, then AutoModpack's own protocol), never a separate port. Mods found on
Modrinth or CurseForge come from their CDNs (here CurseForge's), anything else from the host.

**Essential, no login.** Both games start and the guest joins over LAN. Essential's network code waits for its terms of
service to be accepted before it connects ("Waiting for Terms Of Service to be accepted before attempting connection").
With its update service unreachable (this machine's egress refused it) it ran the copy of the mod its jar carries.
