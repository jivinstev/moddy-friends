# Friends end-to-end test

Two real Minecraft games on one Linux machine, a host and a friend, installed by this repository's installer
(`java -jar moddy-friends.jar host` and `join <link>`, the jar built from `java/` by `java java/Build.java jar`, which the
harness runs itself when `java/build/moddy-friends.jar` is missing; `--installer-jar JAR` names another) and played through e4all's relay, AutoModpack, Simple Voice Chat and the
Moddy Friends join rule. Each game runs on its own Xvfb display. Not part of `python3 -m unittest`; the harness's own
pieces (the session stand-in, the credentials reader, the switches, the negative control's patch) are unit-tested in
`tests/test_e2e_friends.py`.

**When it runs (F26):** for a new Moddy Friends release or ladder, a multiplayer mod pin (e4all, Simple Voice Chat,
AutoModpack), a new version or a change to the join path. A bundle that only moves Moddy, Moddy Worlds or NeoForge
pins is the pin check's (`tools/pin-check.py`, `.github/workflows/pin-check.yml`), never this test's, and tier 2 is
never run for one.

One harness, `harness.py`, with two switches:

| switch | tier 1 (CI) | tier 2 |
|---|---|---|
| `--session` | `stub`: `standin.py`, a local stand-in for Mojang's session service | `real`: the accounts in `--credentials DIR` |
| `--lobby` | `local`: `lobby/lobby.py` run on this machine over http | `prod`: the production lobby |

**Tier 1 is `--session stub --lobby local`**, with no account and no secret. The stand-in gives two named test players
(`TestHost`, `TestFriend`) stable v4 uuids and answers `join`, `hasJoined` and the name and profile lookups. Both games
are pointed at it (`-Dminecraft.api.session.host`, `services.host`, `account.host`, `auth.host`), and so is the local
lobby (`LOBBY_MOJANG_HAS_JOINED`, which defaults to Mojang's address), and the installer's name check (the jar's hidden
`--mojang-standin http://127.0.0.1:PORT`, which takes a loopback address only). **Online Mode stays on**: every join is checked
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
python3 tests/e2e/friends/harness.py --mc 1.21.8 --moddyfriends mod/build/libs/moddyfriends-*.jar \
    --work /tmp/e2e/work --out /tmp/e2e/out
python3 tests/e2e/friends/verdict.py --result /tmp/e2e/out/result.json
```

- `--path relay` (the default) goes through e4all's relay; it needs the relay's broker reachable. `--path lan` joins
  the host's LAN port instead: the relay, the lobby and the next-session checks are then SKIP, and a CI verdict allows
  no SKIP.
- `--no-voice` skips the audio rig (`../lan/audio-rig.sh`) and the three voice checks.
- `--seed-minecraft DIR` hard-links a Minecraft directory that already holds 1.21.8 and NeoForge, to save the download.
- `--bundle ID` installs that bundle (from `bundles/`). The default is the newest bundle that lists `--mc`, so a version
  an interim bundle leaves out (2026-12-04.2 lists only 1.21.8) is tested with the last bundle that has it
  (2026-12-04.1 lists every supported version).
- **Which Moddy Friends runs.** `--moddyfriends JAR` is a jar under test: both games get it, replacing whatever the
  installer installed, and the log says so. Without it, the jar the installer installed from the bundle's pin is what
  runs (a 1.21.8 run with 2026-12-04.2 proves the pinned pre-release); a bundle that pins none for that version
  (`enabled: false`, or no pin for the version) stops the run, asking for `--moddyfriends`. `--break join-rule`
  always builds its own jar and replaces the installed one.
- `--mod-src DIR` is the `mod/` folder `--break join-rule` builds from (default: this checkout's).
- The Gate C carrier is pinned for every version its release has a jar for (`CARRIER_SHA256`: 1.21.1, 1.21.3, 1.21.4,
  1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3); another version stops the run before any game starts.
- `--break join-rule` is the **negative control**: it builds Moddy Friends from `mod/` with the join rule turned off
  (everyone admitted). The run must go red on `join.refused-not-friend` and `join.madeup-refused`; `verdict.py
  --control broken-join-rule` exits 1 when it does and 3 ("THE CONTROL DID NOT WORK") when it does not.
- `--out` gets both games' logs, screenshots, the playtest reports, `installer.log`, `result.json` and `summary.md`.

In CI: Actions → **e2e** → Run workflow (`.github/workflows/e2e.yml`). Inputs: `versions` (comma-separated, default
`1.21.8`; one job per version), `moddyfriends` (empty: the jar the bundle installs, or, when it pins none for that
version, one built from `mod/`; `build`: built from `mod/` whatever the bundle pins; or a GitHub URL to a jar), `mod_ref`
(build `mod/` from this ref instead of the run's), `bundle` (empty: the newest that lists the version), `control`
(`none` or `broken-join-rule`) and `path`. It never runs on a push or a pull request. `mod/` builds one Minecraft version
(`minecraft_version` in `mod/gradle.properties`), and a version it does not build needs a jar from somewhere else:

- **1.21.8 once `main`'s `mod/` builds another version**: with `moddyfriends` empty the bundle's pinned jar runs and
  nothing is built; to test other code, `moddyfriends = build` with `mod_ref` naming a ref whose `mod/` builds 1.21.8, or
  `moddyfriends =` the URL of a release jar (for example `moddyfriends-0.2.0-mc1.21.8`'s asset). The
  control builds from `mod_ref` too.
- **a ladder rung no bundle lists yet**: run on its branch (`mod/` builds that version), with `bundle` left empty or
  naming a bundle that lists the version. Every artifact passes
`tools/secret-scan.py` before upload; a finding uploads nothing.

## What it checks

| id | what |
|---|---|
| `install.*` | the installer makes the host's instance and invitation, and the friend's profile; both have e4all, Simple Voice Chat, AutoModpack and Moddy Friends, AutoModpack pins Moddy Friends, Online Mode is on |
| `host.opens`, `host.online`, `host.no-guest-commands` | the host opens to friends with Online Mode on and no commands for guests |
| `host.amp` | AutoModpack follows the session's address (relay) |
| `lobby.not-yet`, `lobby.advertised` | the local lobby shows the game to no one before the add, and to the friend after it (relay) |
| `join.refused-not-friend`, `join.add-as-friend`, `join.add-works` | a real account not on the list is refused with "You can't join this game.", the host is offered [Add as friend], and its command adds the friend |
| `join.refused-message-shown`, `join.madeup-message-shown` | the refused player's own screen says "You can't join this game." (read off the refused frame by Tesseract OCR: the game logs no reason for a refusal at login) |
| `join.add-by-name` | `--smoke` only: the host adds the friend by name from Play with Friends in the pause menu (the game's own name lookup) |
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
- When a pack file is on neither Modrinth nor CurseForge, the review screen shows a red warning and a risk box, and
  Download stays disabled until the box is ticked. The box itself is locked for a ten-second read countdown after the
  screen opens (a click before then does nothing). The harness waits that out, ticks the box (`tick_risk_box`), and
  presses Download only once a frame shows Download live (`*-amp-risk-ticked-N.png`). `amp.no-not-found` still fails
  such a run: in CI every pack file must be found.
- The carrier jar in the host's `mods/` is excluded from AutoModpack's pack (`automodpack/server.conf`), or the friend
  would be sent it.
- The harness puts the Moddy Friends jar under test into both instances itself, replacing any copy the bundle pins.
- `/moddyfriends add` is a client command, so the harness types it into the host's chat (`xdotool`), as the [Add as
  friend] button does.

A check can also be **KNOWN**: it failed on a version for a filed reason listed in `verdict.py`'s `KNOWN_ISSUES`. The
summary shows it with its issue; it does not fail the run. Remove the row in the change that fixes it.

## The smoke

`--smoke` runs only the checks tier 2 needs a real signed-in account for (`verdict.py`'s `SMOKE_CHECKS`, each with
what it proves): the host opens through the relay, the lobby before and after the add, the refusal and its words on the
friend's screen, the host adding the friend **by name** from Play with Friends (where the full run types [Add as friend]'s
command), the friend joining, and the log rule. It skips voice, AutoModpack's checks, guest commands, the next session
and the made-up account, which tier 1 has checked on the same build. The verdict fails a smoke that did not run one of
`SMOKE_CHECKS`. The e2e workflow's `smoke` input runs it with the stand-in, which proves the flow itself for free.
The harness clicks Moddy Friends' Play with Friends button by its place (top left, at the window's automatic GUI
scale), not by its label: releases before #36 labelled it "Friends", the same as Minecraft's own button from 26.2, and
the carrier's `@click button` takes the first match. The point clicked is inside both the old and the new button.

## A mod only the host has (`--host-mod`, on demand)

`--host-mod JAR` (repeatable) is a short run of its own, for when the question is "does AutoModpack carry a mod the
host has and the friend does not, through e4all's relay, and take it away again?". It is **on demand only**: no
workflow or schedule runs it. Bring a jar that is on neither Modrinth nor CurseForge (check its sha512 with Modrinth's
`POST /v2/version_files`), so AutoModpack's red "not found" risk screen is pressed through too; keep the jar out of the
repository.

```bash
python3 tests/e2e/friends/harness.py --mc 26.2 --host-mod /path/to/a-mod.jar --work /tmp/e2e/work --out /tmp/e2e/out
python3 tests/e2e/friends/verdict.py --result /tmp/e2e/out/result.json
```

The host starts with the jar in its `mods/`, has the friend on its list (written to its friends file), and the friend joins through the relay
(AutoModpack's review, the restart, the join). `hostmod.synced`: the friend's game loads the jar's mod ids (read from
its `neoforge.mods.toml`) and the friend's computer has a file with the jar's sha256. Then the host closes, deletes
the jar and starts again (AutoModpack makes its pack at each start), and the friend joins once more.
`hostmod.removed`: the friend's game no longer loads the mod and no copy is left in its game folder (AutoModpack keeps
replaced and removed files in its own store, its instance timeline, so a player can roll back; the detail lists them). Each detail lists the friend's
launches and AutoModpack's screens. No refusal, lobby, voice, next session or made-up account: the full run checks those.

## A friend on an older bundle (`--friend-bundle`, on demand)

`--friend-bundle ID` is a short run of its own, for "a friend installed a while ago; the host installed since: can the
friend still play, and what does their game run afterwards?". It is **on demand only**: no workflow or schedule runs
it. `--with-moddy` (usable with any run) installs Moddy and every Moddy Worlds world the bundle has a full release of,
on both sides, where the default installs neither.

```bash
python3 tests/e2e/friends/harness.py --mc 1.21.8 --bundle NEW --friend-bundle OLD --with-moddy \
    --work /tmp/e2e/work --out /tmp/e2e/out
python3 tests/e2e/friends/verdict.py --result /tmp/e2e/out/result.json
```

The friend installs first, from an invitation naming bundle `OLD` (what a host still on `OLD` would have sent), and
never runs the installer again, as a player with a profile does not; the host installs `NEW` and has the friend on its
list. The friend joins through the relay and AutoModpack's screens (`friendbundle.joined`). Since F29 the host's
AutoModpack leaves Moddy and the Moddy Worlds out of the pack, so the versions the friend's game loaded must be its
OWN, the ones in its own `mods/` (`friendbundle.join-versions`), and AutoModpack must not have shown it the "not found"
risk screen (`friendbundle.no-risk-screen`, read off the review screen's layout). Then the friend starts the same
profile alone and opens a world of its own, a copy of the host's (`friendbundle.solo`), with its own versions again
(`friendbundle.solo-versions`); `friendbundle.no-duplicate` reads every launch for a duplicate mod. `result.json` lists the Moddy and Worlds versions each launch loaded (`friend_versions`) and every
Moddy and Worlds jar on the friend's computer before, after the join and after the solo start (`friend_jars_*`).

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
