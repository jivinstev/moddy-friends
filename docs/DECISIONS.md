# Decisions

Each row: the question, the current recommendation, and its state (OPEN = waiting for the owner).

| # | Question | Recommendation | State |
|---|---|---|---|
| F1 | Who is it for? | Anyone. For a young child, the parent decides and runs the installer. No age gate; the pages link to each third-party mod's terms and privacy policy, and the setup guide says how a parent allows multiplayer for a child Microsoft account. | TAKEN (decided 2026-12-02) |
| F2 | Transport | **Superseded by F13 (2026-12-04): e4all, with Simple Voice Chat and AutoModpack.** Was: Essential (friends, invites and relayed voice in one mod); e4mc only as the fallback if Essential fails the spike. Bundles from `2026-12-04.1` pin e4all; the `2026-12-02.*` bundles, which pin Essential, stay so their invitations still read. | SUPERSEDED (decided 2026-12-02, superseded 2026-12-04) |
| F3 | Mod sync in V1 | The invitation pins the shared set (a bundle id plus the host's Moddy version) and the guest installer installs exactly that. AutoModpack is added once the spike proves it works through Essential's relay, labelled beta. (Superseded by F12: AutoModpack cannot work through Essential's relay; the host's other mods go through Modrinth instead.) | TAKEN (decided 2026-12-02) |
| F4 | Guest launcher | The official Minecraft Launcher: a new isolated profile per host, as mc-mod-version-upgrade's player installer already makes. | TAKEN (decided 2026-12-02) |
| F5 | Moddy's resource pack is pushed to guests from 127.0.0.1 and is required | Fix in Moddy itself: a guest that has the mod is not pushed the pack; a world opened to LAN advertises a reachable address. | TAKEN (decided 2026-12-02), in progress |
| F6 | Moddy by default | On by default for the host; guests follow the host's exact version; Moddy Worlds opt-in. Moddy is installed from its **GitHub releases** (Modrinth approval may take months): the newest full release for the Minecraft version, so a current release is promoted on GitHub after this week's version round succeeds. | TAKEN (decided 2026-12-02) |
| F7 | Where the code lives | This repository: bundle pins, invitation format, host/join/repair. mc-mod-version-upgrade: only generic improvements, if any (it names no mod). Moddy: the F5 fix. The website: the landing pages. | TAKEN (2026-12-02: a separate repository) |
| F8 | Licence of this repository | MIT, matching mc-mod-version-upgrade whose installer code it reuses. | TAKEN (decided 2026-12-02) |
| F12 | "Keep your mods" (#3): do friends get the host's other mods, beyond the pinned set? | **Superseded by F13 and F17 (2026-12-04): the host's other mods reach the friends through AutoModpack**, which works through e4all; no installer writes `mods` into a new invitation any more (every new code is v1), and the join no longer installs the listed mods. Both installers still read a v2 code (the extra ids are ignored). The decision as it was: **Yes, through Modrinth, without AutoModpack.** AutoModpack opens a second connection to the address the player joined, and Essential's tunnel carries one connection to a name that is not in DNS (#3's evidence), so it cannot work through Essential. Instead `host` hashed the instance's other enabled jars (sha512) and looks them up in one `POST /v2/version_files`; each one whose jar matches a Modrinth file hash for hash, in a version whose loaders include NeoForge, and not server-only (`client_side: "unsupported"`), goes into the invitation by its Modrinth version id (v2). The version's `game_versions` does not decide it (owner, 2026-12-03): the host already runs that exact file on this Minecraft, and the friend gets the identical file, checked by hash; when Modrinth's listing does not name the host's Minecraft, the host's list and both state files say so ("listed for 1.21.6", `mod_notes`). A shared mod's required dependency that is neither shared nor in the bundle is named to the host. The rest (CurseForge-only, homemade) are listed for the host by name: there is no server, and CurseForge needs an API key. Nothing is uploaded. `join` resolves the ids in one `GET /v2/versions`, installs each version's primary file from cdn.modrinth.com checked against Modrinth's sha512 (the same rule: refused for a loader that is not NeoForge or a hash mismatch, never for `game_versions` alone), skips one that is gone or refused with a line, reports a required dependency that is neither listed nor in the bundle and never adds it, and records every file in the state file. A host's change means a new link; the friend's next `join` adds the new and moves what is no longer listed to `mods-removed-moddy-friends/`. | SUPERSEDED (taken 2026-12-03, superseded 2026-12-04) |
| F9 | Minecraft versions | **Every version where the multiplayer mods all have NeoForge builds**, resolved from Modrinth, not a fixed list. Moddy is offered where it has a release for that version; on a version without one the installer says plainly that Moddy is not available there and friend play still works. **Recomputed for F13 (2026-12-04, bundle `2026-12-04.1`)**: the mods are now e4all, Simple Voice Chat and AutoModpack 5.0.0-rc.7 (F17). Supported: 1.21.1, 1.21.4, 1.21.5, 1.21.6, 1.21.7, 1.21.8, 1.21.10, 1.21.11, 26.1, 26.1.1, 26.1.2, 26.2, 26.3. Left out: 1.21.2, 1.21.3 and 1.21.9, each because AutoModpack 5.0.0-rc.7 has no NeoForge build for it (the reason the bundle records). Moddy has a full release on 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2 and 26.3. History: on 2026-12-02, with Essential, the list was 1.21.1, 1.21.8, 1.21.11, 26.1.2, 26.2, 26.3 (1.21.10, 26.1 and 26.1.1 had no Essential build). | TAKEN (decided 2026-12-02, recomputed 2026-12-04 for F13) |
| F11 | Code signing | **Unsigned releases, and the paste line is the main install** (owner, 2026-12-04, #14): a player pastes `curl -fsSL <release>/install.sh \| sh` (macOS, Linux) or `& ([scriptblock]::Create((irm <release>/install.ps1)))` (Windows), which runs the jar on the Java the Minecraft Launcher already installed. `curl` and `irm` mark nothing they download and a pasted script is never checked, so neither Gatekeeper nor SmartScreen asks anything. The double-click downloads stay as the fallback, with honest Open Anyway (macOS 15+: System Settings > Privacy & Security) and Run anyway steps in the release notes and the README. **Revisit signing** if Smart App Control (or a later Gatekeeper change) blocks the paste path, or before a wide launch (options: Azure Trusted Signing for Windows, an Apple Developer account plus notarization for macOS). | TAKEN (2026-12-03; the paste line 2026-12-04) |
| F13 | Transport review: is Essential still the transport? | **e4all** (MIT, a fork of e4mc): measured 2026-12-03 with two real accounts, it carries the game and Simple Voice Chat both ways (also with the friend's UDP blocked), with no age, account or terms screen, and AutoModpack works through it. Essential is parked (its first screen requires 13+/18+, and AutoModpack cannot reach a host through it). What e4all lacks is added by our own mod (F15, F16); the plan is `docs/FRIENDS_MOD_PLAN.md`. Exit: the two-real-homes test (P5). Open: the address is new every session (P3), and e4all runs on e4mc's relays. | TAKEN (decided 2026-12-04, building) |
| F14 | e4all's "Online Mode" (whether the host's game checks that each player owns a real Minecraft account) | **Always on, locked.** It is a safety feature: off, anyone with the address can join with no account and any name. How it is locked (a config the installer writes, or a small change) follows from the e4all test. | TAKEN (decided 2026-12-03) |
| F15 | Who can join a host's game? | **Only real accounts on the host's friends list.** The host keeps a list, one file per computer user shared by the installer and the mod; a name is added only once Mojang confirms it, and the account id is what is stored. The host's game refuses a made-up account (whatever Online Mode says) and any account not on the list, and refuses every guest if the list cannot be read. Format and rule: `docs/FRIENDS_MOD_PLAN.md`. | TAKEN (decided 2026-12-04) |
| F16 | Where the friends list, the Online Mode lock and the other e4all settings live | **Moddy Friends, a small NeoForge mod of our own** in this repository (`mod/`, MIT), installed next to e4all: the join rule, Online Mode kept on (config, command and buttons), no commands for guests, e4all's Discord welcome off, an in-game Friends screen. It changes nothing inside e4all; the safety rule relies only on Minecraft's own account ids. One jar per supported Minecraft version, published in this repository's releases. | TAKEN (decided 2026-12-04) |
| F17 | AutoModpack with e4all | **Yes, always: AutoModpack keeps friends' mods and settings in sync** (owner, 2026-12-04: it syncs more than mods, and reimplementing its sync and error handling in the installer would be error-prone). Do not reopen this. Host and guest both run it; the installer installs only what is needed to connect (NeoForge, e4all, Simple Voice Chat, AutoModpack, Moddy Friends, Moddy) and AutoModpack brings the rest. Moddy Friends points AutoModpack at each session's new address and gives the host a copyable `address#amp1=<fingerprint>`, which skips its certificate screen. Each host gets its own guest profile (F4), so AutoModpack removing what is not in the pack never touches a player's own game. Supersedes F12's invitation mod list for new invitations. | TAKEN (decided 2026-12-04) |
| F18 | Finding a friend's game without an invite link | **A lobby on moddythewishwatch.com that only carries advertisements** (owner, 2026-12-04): a host advertises its current e4all address to an allow list; a friend's game reads the advertisements that name it. The site never carries game, voice or pack traffic, keeps nothing but memory, logs nothing but operational counts (COPPA), and answers a player who is not allowed exactly as it answers one looking for a player who is not hosting. Friends lists are made, checked and stored only on players' computers. Protocol and open points: `docs/LOBBY_PROTOCOL.md`. | TAKEN (2026-12-04; protocol and its four open points approved the same day), building |
| F19 | Versions and Moddy for the lobby | **Long term, 1.21.8 and newer, with Moddy installed** (owner, 2026-12-04: it is a Moddy service). For now the earlier versions stay offered. | TAKEN (2026-12-04); the long-term cut is not scheduled |
| F20 | The lobby review: one-sided listings, AutoModpack's screens, refusal words, the game's log | **Approved as recommended** (owner, 2026-12-04): a host listing a friend who has not listed the host stays a lobby answer that rule M hides in the friend's game; AutoModpack's own first-join screens stay; every refusal at the host's door reads the one line "You can't join this game."; the game's log names no player, account id, address or invite. `docs/LOBBY_PROTOCOL.md` "Decided", `docs/FRIENDS_MOD_PLAN.md` "The join rule". | TAKEN (decided 2026-12-04), built |
| F21 | Until the version ladder ships, what do players get on 1.21.8? | **An interim release, 1.21.8 only** (owner, 2026-12-04, #10 "The plan, locked in"). The branch `stable-1.21.8`, made at `dadf426` (main, CI green), is the known-good 1.21.8 and is kept as a long-lived branch: only a fix the interim players need lands there; it is not a ladder rung, and `neoforge-1.21.8` stays free for the ladder. Moddy Friends 0.1.0 is built from it and published as the **pre-release** `moddyfriends-0.1.0-mc1.21.8` by `.github/workflows/mod-prerelease.yml` (dispatch only, refuses any other ref and an existing tag; interim, deleted once the ladder's Port CI releases). The bundle `2026-12-04.2` enables `moddyfriends` for **1.21.8 only**, pinned to that jar by URL, size and sha512, with e4all held at 2.5.5 (the version it was tested with); it is the one bundle allowed to pin a pre-release, and says so (`interim`). Every other version is `unsupported` ("Moddy Friends is not released for this version yet"): without the mod a host's game has no join rule (F15). Both installers install a GitHub-sourced mod (download, sha512 check, state file, repair, uninstall), which the ladder needs anyway; `tools/pin-bundle.py` pins Moddy Friends from this repository's full releases only, a pre-release only with `--interim`. An installer pre-release carries the bundle, and the website's download buttons and paste line are pinned to that installer tag (not `releases/latest`), the Play with Friends pages unlisted. The switch-over: once the ladder's rungs pass and are released as full releases, the installers install from them, the website moves to that installer release, and `stable-1.21.8` is retired. **Done 2026-12-05**: bundle `2026-12-05.3` pins the ladder's full releases (0.2.0) on every supported version, so `mod-prerelease.yml` is removed and `stable-1.21.8` retired; the pre-release `moddyfriends-0.1.0-mc1.21.8` is kept (owner, 2026-12-05), because bundles `2026-12-04.2` to `2026-12-05.2`, which invitations from installer v0.4.0 and v0.4.1 name, pin it. | DONE (2026-12-05) |
| F22 | One installer or two? | **One: the jar** (owner, 2026-12-05). The Python installer (`friends.py` and its modules) is removed; `moddy-friends.jar` (`java/`) is the installer, in its window and on the command line. The paste line (`bootstrap/install.sh`, `install.ps1`) runs only the jar: with no Java 21 or newer it prints its one line (play Minecraft once, then paste again) for every command, and downloads no portable Python; a release no longer carries `moddy-friends.zip`. The jar still reads, repairs and uninstalls what the Python installer installed (`tests/fixtures/state/`). The Python left in the repository is tooling: the bundle and invitation modules (`moddy_friends/bundle.py`, `invite.py`) for `tools/pin-bundle.py`, `tools/release-bundle.py` and the tests, the scans, and the end-to-end harnesses, which now run `java -jar moddy-friends.jar`. | TAKEN (decided 2026-12-05) |
| F23 | One installer, two ways to play (#22) | **Three choices on the first screen** (owner, 2026-12-05): **Let friends join my game** (`host`), **Join a friend's game** (`join`) and **Just install Moddy** (`solo`); Your friends and Fix my setup are smaller buttons below. Just Moddy is NeoForge and Moddy only, in a launcher profile "Moddy" (`instances/moddy-solo-<mc>`), on the versions in the bundle's optional `solo` (from `2026-12-05.1`; an older bundle offers its versions with a full Moddy release). `host` with no game it can host from makes a new one, profile "Play with friends" (`instances/moddy-host-<mc>`, state `new_game`), and `--new-game` asks for it. `join <code>` alone opens the window at the invitation's confirmation (`--yes` or no display: the terminal); the code stays untrusted text, refused before anything is written. | TAKEN (decided 2026-12-05) |
| F24 | Minecraft versions NeoForge only ever had a beta (test) release for | **Never offered; an existing game on one is greyed with one plain line** (owner, 2026-12-05: "just not offer it on new installs and gray out any existing installs on those versions … super lightweight and realtime"). The bundle's optional `beta_only` (from `2026-12-05.2`: 1.21.2, 1.21.6, 1.21.7, 1.21.9, 26.1, 26.1.1, from MMVU's `versions.json` `stable: false`, checked against NeoForge's maven 2026-12-05; `tools/pin-bundle.py` writes it from the maven) lists them; they are in neither `versions` nor `solo`, are left out of the summary (website, README), and keep an `unsupported` reason an older installer shows. No picker lists them and no banner names them. A game on one, in host's Choose your game or Fix my setup, shows "Minecraft X only ever had a test version of NeoForge, so Moddy can't be added to it." and cannot be picked (Fix my setup can still remove it); `host --instance`, `host --new-game --mc`, `solo --mc`, `join` and `repair` for one refuse with that line. Any other version Play with friends does not cover reads "Play with friends isn't ready for Minecraft X yet." in the window. | TAKEN (decided 2026-12-05) |
| F25 | Our in-game button and screen's name, now that Minecraft has its own "Friends" button (#36) | **"Play with Friends"** (owner, 2026-12-05), on every version: the pause and title screen button and the screen it opens, the same name as the website and the installer use. The list itself is unchanged: two-way in effect (a game is shown only to mutual friends, rule M, and only the host's list decides who joins). Whether Minecraft's own list (26.2+) ever replaces or feeds ours is #37, open. | TAKEN (decided 2026-12-05) |
| F26 | How a bundle is tested, and Moddy and Moddy Worlds ahead of their full releases | **By what moved** (maintainer, 2026-12-05: "This shouldn't take 4 hours … I don't think this should require tier 2 at all"). A bundle that only moves Moddy, Moddy Worlds, NeoForge or Just Moddy pins gets the **pin check** (`tools/pin-check.py`, `pin-check.yml`): per moved version, the installer's own host install, then NeoForge's server with exactly those mods, started and stopped; minutes on GitHub, no account. Moddy Friends, a multiplayer mod, a new version or the join path gets the end-to-end test, tier 1, on GitHub; tier 2 never for a pin bump. The maintainer may pick a whole ladder of Moddy or Moddy Worlds pre-releases ahead of its full release: `pin-bundle.py --take moddy|isle|arena=X.Y.Z` pins it as the release on every version that has it, and the bundle says so (`interim`). First: bundle `2026-12-05.4`, Moddy 1.0.23, Isle 0.1.8 (1.21.8 to 26.2) and Arena 0.1.9. | TAKEN (decided 2026-12-05) |

## Invitation format (v1; v2 from F12 is still read)

`https://www.moddythewishwatch.com/friends/join#i=<code>`, where `<code>` is the unpadded base64url encoding of a UTF-8
JSON object, at most 1024 characters for v1. The installer takes the same code: `join <code>`. v2 is below: since F13
and F17 no installer writes one (the host's other mods come through AutoModpack), but both still read it.

```json
{"v": 1,
 "host": {"name": "ExamplePlayer", "uuid": "0123456789abcdef0123456789abcdef"},
 "mc": "1.21.8",
 "neo": "21.8.57",
 "bundle": "2026-12-02.1",
 "moddy": "1.0.17",
 "worlds": ["isle"]}
```

| field | rule |
|---|---|
| `v` | exactly `1`; anything else is refused with "this invitation needs a newer installer" |
| `host.name` | `^[A-Za-z0-9_]{3,16}$` (a Java Edition name) |
| `host.uuid` | `^[0-9a-f]{32}$` |
| `mc` | one of the Minecraft versions the bundle `bundle` lists |
| `neo` | `^[0-9]+(\.[0-9]+){2,3}(-beta)?$` (three numbers, or four as NeoForge for Minecraft 26.x has: `26.3.0.117`), and the bundle must list it for `mc` |
| `bundle` | `^[0-9]{4}-[0-9]{2}-[0-9]{2}\.[0-9]+$`; a bundle published in this repository's releases |
| `moddy` | `null` or `^[0-9]+\.[0-9]+\.[0-9]+$`; a Moddy release that exists for `mc` |
| `worlds` | a subset of `["isle", "arena"]`; empty unless `moddy` is set |

### v2 (F12, 2026-12-03)

v1's fields with `"v": 2`, plus `mods`: the host's other mods, as Modrinth version ids. The whole code is at most 8192
characters. It is not compressed: the largest v2 code (300 ids, a 16-letter name, both worlds) is about 4,700
characters, so plain base64url JSON fits, and both installers keep one strict decoder.

```json
{"v": 2, "host": {...}, "mc": "1.21.8", "neo": "21.8.57", "bundle": "2026-12-02.2", "moddy": "1.0.17", "worlds": [],
 "mods": ["AANobbMI", "P7dR8mSH", "hmsBwSPX"]}
```

| field | rule |
|---|---|
| `v` | `1` or `2`; anything else is refused with "this invitation needs a newer installer" (so a v1-only installer refuses a v2 code that way) |
| `mods` | v2 only, required: a list of 1 to 300 strings, each `^[A-Za-z0-9]{8}$`, no repeats, in sorted (codepoint) order; anything else is refused. A v1 invitation has no mods (a `mods` field in a v1 code is ignored, as any unknown field is) |
| length | a v1 code at most 1024 characters, a v2 code at most 8192 |

Until 2026-12-04 a host with no other mods to share got a v1 code, which every installer and the current website read;
since then every host does. A v2 code still joins: its `mods` are checked as below and then not installed. The ids are not
URLs: `join` turns each into a download only through Modrinth's API, and downloads only from cdn.modrinth.com.
`tests/fixtures/invites.json` holds codes and the answers both installers must give (`tests/test_invite.py`,
`InviteTest.java`).

Unknown fields are ignored. Nothing in an invitation is a URL, a path or a command: every download comes from a
provider the bundle names (Modrinth's CDN, or a GitHub release asset of a repository the bundle names), checked
against the hash the bundle pins. An invitation is setup metadata, not permission to join: the host opens a world to
LAN, e4all gives an address (new every session), the host sends it, and the friend joins it through Direct Connection.
Only accounts on the host's friends list are admitted (F15, enforced by Moddy Friends, F16); the invitation itself
admits nobody.

## Implementation notes

Details the installer had to fix that the decisions above leave open; each can be changed.

- **F9, which builds count.** A mod's NeoForge build for a Minecraft version counts when it is a `release`, else a
  `beta` (the bundle records the channel); e4all's Android builds are skipped. AutoModpack is pinned to one version,
  5.0.0-rc.7 (F17), so only its builds count. (Until 2026-12-04, with Essential, an Essential build also had to be from
  Essential's newest version, `current_only`: a live network service. That rule went with Essential; the 2026-12-02 pin
  run it shaped gave 1.21.1, 1.21.4, 1.21.8, 1.21.11, 26.1.2, 26.2 and 26.3.)
- **The host's settings files (F14, F17).** `host` sets two keys in `config/e4all/e4all.toml` (`offlineMode = false`,
  `welcomeShown = true`) and leaves every other line alone, and writes `automodpack/server.conf` only when there is
  none: AutoModpack's factory settings with `auto-exclude-server-side-mods` off, so every jar in the host's `mods/`
  reaches the friends. Both are recorded in the state file; repair puts back only those keys and the file it wrote, and
  uninstall deletes a file only if it made it and nothing has changed it since.
- **F6, which Moddy.** The host gets the bundle's newest full Moddy release for the version. A Moddy jar already in the
  host's instance is kept when it is byte for byte a release the bundle pins (its newest full release or its newest
  pre-release), and the invitation names that version; guests install exactly it.
- **Release flags without GitHub's API.** The pin tool reads Moddy's and Moddy Worlds' releases through GitHub's API
  when it answers, else from git tags, the release page and the jar itself (hashed by the pin tool,
  `sha256_source: computed`). When the full/pre-release flag cannot be read, it is recorded as `unknown`, never
  guessed. The installer never installs an `unknown` Moddy by default (F6 says full release); for a Moddy World, which
  the host asks for by name, it uses the `unknown` pin when no full release is known, and says so.
- **`neo` (corrected 2026-12-02).** The rule first written here took three numbers only, which cannot name NeoForge
  for Minecraft 26.x; that was a mistake in the spec, corrected in place (still `v: 1`). The bundle pins one NeoForge per Minecraft version (Moddy's own pin at its release's tag, else the newest
  NeoForge of the line) and the invitation carries that one. A host whose instance runs another NeoForge of the same
  line is told which version the friends get.
- **#2, the Java installer (2026-12-03).** Option (a), a rewrite in Java, as the owner approved. Two choices made while
  building it:
  - *Build tool:* `java java/Build.java`, a single-file Java program that compiles, tests and jars with the JDK's own
    compiler. Gradle needs its wrapper jar committed, which this repository refuses (`tools/bundle-check.py`), or a
    Gradle on every machine and CI runner; a JDK is all the single file needs. The tests use a twenty-line runner
    rather than JUnit for the same reason: nothing to download.
  - *The Modrinth App's `app.db`:* read with a minimal read-only SQLite reader written from the published file format
    (`java/src/moddyfriends/Sqlite.java`, about 350 lines: the header, b-tree pages, overflow chains, records, the
    write-ahead log). Skipping it would leave every profile made by a current Modrinth App (which no longer writes
    `profile.json`) out of the picker, with only "choose its folder" as the way in. It is tested against databases
    Python's `sqlite3` writes.
