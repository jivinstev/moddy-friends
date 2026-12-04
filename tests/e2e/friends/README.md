# Friends end-to-end test

Two real Minecraft games on one Linux machine, a host and a friend, installed by this repository's installer
(`friends.py host` and `friends.py join <link>`) and played through e4all's relay, AutoModpack, Simple Voice Chat and the
Moddy Friends join rule. Each game runs on its own Xvfb display. Not part of `python3 -m unittest`; the harness's own
pieces (the session stand-in, the credentials reader, the switches, the negative control's patch) are unit-tested in
`tests/test_e2e_friends.py`.

One harness, `harness.py`, with two switches:

| switch | tier 1 (CI) | tier 2 |
|---|---|---|
| `--session` | `stub`: `standin.py`, a local stand-in for Mojang's session service | `real`: the accounts in `--credentials DIR` |
| `--lobby` | `local`: `lobby/lobby.py` run on this machine over http | `prod`: the production lobby |

**Tier 1 is `--session stub --lobby local`**, with no account and no secret. The stand-in gives two named test players
(`TestHost`, `TestFriend`) stable v4 uuids and answers `join`, `hasJoined` and the name and profile lookups. Both games
are pointed at it (`-Dminecraft.api.session.host`, `services.host`, `account.host`, `auth.host`), and so is the local
lobby (`LOBBY_MOJANG_HAS_JOINED`, which defaults to Mojang's address). **Online Mode stays on**: every join is checked
against the stand-in, as against Mojang. The one exception is the made-up-account check, which turns Online Mode off with
the test-only switch `moddyfriends.testOnlyLeaveOnlineModeAlone` to prove a made-up account is still refused.

e4all, AutoModpack and Simple Voice Chat are the real mods, downloaded by the installer from their official channels,
pinned by version and hash in the bundle. The host's script runs in the Gate C carrier's PLAYTEST mode
(mc-mod-version-upgrade's `gatec-carrier-<mc>.jar`, downloaded from its release and checked against the sha256 in
`harness.py`'s `CARRIER_SHA256`); the friend is a plain game told to join an address (`--quickPlayMultiplayer`). Nothing
is copied from another project into this repository.

## Run tier 1

On a Linux machine with Java 21, Python 3.9+ and Gradle (the version in `mod/gradle-version.txt`):

```bash
sudo apt-get install -y xvfb xdotool imagemagick mesa-utils libgl1-mesa-dri pulseaudio ffmpeg
python3 -m pip install numpy                      # only for the voice checks (tone-detect.py)
gradle -p mod build                               # the Moddy Friends jar under test
python3 tests/e2e/friends/harness.py --mc 1.21.8 --moddyfriends mod/build/libs/moddyfriends-1.21.8-*.jar \
    --work /tmp/e2e/work --out /tmp/e2e/out
python3 tests/e2e/friends/verdict.py --result /tmp/e2e/out/result.json
```

- `--path relay` (the default) goes through e4all's relay; it needs the relay's broker reachable. `--path lan` joins
  the host's LAN port instead: the relay, the lobby and the next-session checks are then SKIP, and a CI verdict allows
  no SKIP.
- `--no-voice` skips the audio rig (`../lan/audio-rig.sh`) and the three voice checks.
- `--seed-minecraft DIR` hard-links a Minecraft directory that already holds 1.21.8 and NeoForge, to save the download.
- `--break join-rule` is the **negative control**: it builds Moddy Friends from `mod/` with the join rule turned off
  (everyone admitted). The run must go red on `join.refused-not-friend` and `join.madeup-refused`; `verdict.py
  --control broken-join-rule` exits 1 when it does and 3 ("THE CONTROL DID NOT WORK") when it does not.
- `--out` gets both games' logs, screenshots, the playtest reports, `installer.log`, `result.json` and `summary.md`.

In CI: Actions → **e2e** → Run workflow (`.github/workflows/e2e.yml`). Inputs: `versions` (comma-separated, default
`1.21.8`; one job per version), `moddyfriends` (empty builds the jar from the ref; or a GitHub URL to a jar), `control`
(`none` or `broken-join-rule`) and `path`. It never runs on a push or a pull request. Every artifact passes
`tools/secret-scan.py` before upload; a finding uploads nothing.

## What it checks

| id | what |
|---|---|
| `install.*` | the installer makes the host's instance and invitation, and the friend's profile; both have e4all, Simple Voice Chat, AutoModpack and Moddy Friends, AutoModpack pins Moddy Friends, Online Mode is on |
| `host.opens`, `host.online`, `host.no-guest-commands` | the host opens to friends with Online Mode on and no commands for guests |
| `host.amp` | AutoModpack follows the session's address (relay) |
| `lobby.not-yet`, `lobby.advertised` | the local lobby shows the game to no one before the add, and to the friend after it (relay) |
| `join.refused-not-friend`, `join.add-as-friend`, `join.add-works` | a real account not on the list is refused with "You can't join this game.", the host is offered [Add as friend], and its command adds the friend |
| `join.friend` | the friend on the list joins |
| `amp.*` | after AutoModpack's first sync: one Moddy Friends jar, e4all and Simple Voice Chat still loaded, every pack file found |
| `voice.*` | a 440 Hz tone host → friend and a 660 Hz tone friend → host, with a silent control |
| `guest.no-commands` | a guest cannot run `/e4all offlinemode` |
| `session.new-address`, `session.straight-in` | a new session has a new address and the friend goes straight in (relay) |
| `join.madeup-refused` | a made-up account is refused even with Online Mode forced off |
| `host.playtest-a`, `host.playtest-b` | the host's PLAYTEST scripts passed (no unexpected ERROR line) |
| `log.names-no-one` | Moddy Friends' log lines name no player, account id, address or invite (F20) |

Notes for whoever changes it:

- AutoModpack's first-join review screen writes no log line when it opens. The harness finds it by pixels on the
  friend's 854x480 window (`amp_review_layout`) and clicks the same places a player would (the risk box, Download, then
  "Yes, close the game"), then starts the game again. A change of AutoModpack's version can move them.
- The carrier jar in the host's `mods/` is excluded from AutoModpack's pack (`automodpack/server.conf`), or the friend
  would be sent it.
- The harness puts the Moddy Friends jar under test into both instances itself while the bundle carries it disabled.
- `/moddyfriends add` is a client command, so the harness types it into the host's chat (`xdotool`), as the [Add as
  friend] button does.

## What tier 1 does not prove

- Real Microsoft/Xbox sign-in and Mojang's real `join`/`hasJoined`: the games sign in to the stand-in.
- Real account uuids (v4), and that a renamed account keeps its uuid: the stand-in's uuids are derived from the names.
- The production lobby (deployment, TLS, Cloud Run proxy headers): tier 1 runs `lobby/` locally over http.
- Mojang's real name lookup behind "Add by name": the stand-in answers it.
- Real home networks (routers, CGNAT, Wi-Fi): both games are on one machine. The two-real-homes test stays.

## Tier 2

Tier 2 is the same harness with `--session real --lobby prod --credentials DIR`, run by the maintainer from their own
infrastructure. `DIR` holds `host.json` and `friend.json` (`{"name", "uuid", "access_token"}`), each mode 600 or it is
refused (`credentials.py`). Every token is masked (`::add-mask::` on GitHub Actions) before use, never printed, and
reaches the game only through a mode-600 argument file deleted once the game has started; command lines in the output
show `--accessToken ***`. **Nothing in this repository fetches, refreshes or stores a token**: the maintainer's tooling
puts the files there and takes them away.
