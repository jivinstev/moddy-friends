# Moddy: Play with Friends (experimental)

**Status: experiment, not released, nothing here is supported yet.**

Goal: make playing modded Minecraft Java Edition (NeoForge) with friends close to as easy as vanilla. The host keeps
their own instance, shares an invitation link, and each friend gets a matching, isolated instance with the same mods,
plus voice chat, without port forwarding.

It does not build a launcher, a relay, a voice system, a friends list or a background service. Transport, friends,
invites and voice come from [Essential](https://modrinth.com/mod/essential) and
[Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat), downloaded from Modrinth at install time and never
bundled here. Moddy (the wish watch) is added by default, from its GitHub releases. The installer never starts the
game, never handles an account token and runs nothing in the background.

## What it does

- **The host** runs `host`: it finds the host's NeoForge instances (the official Minecraft Launcher, Prism/MultiMC,
  the Modrinth App, CurseForge), adds the pinned mods for that instance's Minecraft version to its `mods/` folder
  (other mods stay; an older copy of one of these mods is moved to `mods-replaced/`), looks up the host's Java name,
  and prints an invitation link.
- **The host's other mods come too** ("Keep your mods", F12): after installing, `host` looks up the instance's other
  enabled mods on Modrinth by their sha512 (one request; nothing is uploaded) and puts the ones Modrinth has as
  NeoForge files into the link, by their Modrinth version ids (a file Modrinth lists for another Minecraft version is
  shared all the same, since the host runs it on this one, and marked "listed for ..."). Server-only mods stay with the
  host, and a shared mod's required dependency that is not shared is named to the host.
  A mod Modrinth does not have (a CurseForge-only mod, a homemade one) cannot be shared this way, and `host` lists those
  by name: the friends add them themselves.
- **A friend** runs `join <code>`: it makes a new, separate Minecraft Launcher profile "Play with <host>", with its own
  game folder, the same Minecraft and NeoForge versions and the same mods, the host's other mods included (each from
  cdn.modrinth.com, checked against Modrinth's sha512; one that is gone or does not fit is skipped with a line, never the
  whole join). Running it again repairs it. When the host's mods change, the host runs `host` again for a new link and
  the friend runs `join` with it: what is new is added, and a shared mod no longer listed moves to
  `mods-removed-moddy-friends/`.
- Then both open the game, and the host invites the friend in Essential.

## Commands

```
python3 friends.py host [--instance DIR] [--name NAME] [--no-moddy] [--worlds isle,arena] [--bundle ID] [--yes] [--dry-run]
python3 friends.py join <code or link> [--minecraft-dir DIR] [--yes] [--dry-run]
python3 friends.py repair [--instance DIR] [--yes] [--dry-run]
python3 friends.py uninstall [--instance DIR] [--yes] [--dry-run]
python3 friends.py invite --decode <code or link>
```

- `host`: asks which instance (or `--instance`), refuses a Minecraft version the bundle does not cover (with the
  reason, naming the ones it does), asks for your Java name (or `--name`) and checks it with Mojang, then installs and
  prints the link. `--dry-run` prints the link it would produce, labelled as a dry run, and writes nothing.
  `--worlds` adds Moddy Worlds (they need Moddy); `--no-moddy` leaves Moddy out.
- `join`: checks the invitation strictly (formats v1 and v2, `docs/DECISIONS.md`) and against its bundle before downloading
  anything, installs Minecraft's files, the Launcher's Java and NeoForge (headless, with NeoForge's own installer),
  the mods, and the profile. Close the Minecraft Launcher first: it rewrites its profiles file.
- `repair` puts back any file this installer installed that is missing or changed; `uninstall` moves them to
  `mods-removed-moddy-friends/`, and moves back into `mods/` any jar `host` or `join` had moved to `mods-replaced/`
  (recorded in the state file; an install recorded before that was kept says it has no record and puts nothing back). Both read `.moddy-friends.json`, the record this installer keeps in each instance, and
  touch nothing else: not worlds, not settings, not other mods. `uninstall` leaves a guest's launcher profile (delete
  it in the Launcher if you want).

A player will normally run it through the one-line bootstrap, which needs no Python (it fetches a pinned portable one
when there is none) and checks the installer's zip against the sha256 stamped into it:

```
curl -fsSL https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.sh | sh -s -- join <code>
& ([scriptblock]::Create((irm https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.ps1))) join <code>
```

`python3 tools/release-bundle.py --out DIR --tag v<X.Y.Z> [--jar java/build/moddy-friends.jar]` builds a release's
files: `moddy-friends.zip` (deterministic), the stamped `install.sh` and `install.ps1`, every `bundle-<id>.json`, with
`--jar` the windowed installer's downloads (below), and `SHA256SUMS`. A release is cut by
`.github/workflows/release.yml` from a tag `v<X.Y.Z>` on `main` (push the tag, or run the workflow with it): it builds
and tests the jar on Temurin 21, builds those files and publishes them as a GitHub **pre-release**. A person promotes
it to a full release; until then `releases/latest/download/...` links do not reach it (they resolve full releases only).

## Download and run (the window)

From the [releases](https://github.com/jivinstev/moddy-friends/releases), take the download for your computer:

| Your computer | Download | Then |
|---|---|---|
| Windows | `Moddy-Friends-Windows.zip` | Unzip it, open the "Moddy Friends" folder, double-click **Moddy Friends.cmd** |
| macOS | `Moddy-Friends-macOS.zip` | Open it, then in the "Moddy Friends" folder right-click **Moddy Friends.command** and choose **Open** |
| Linux | `Moddy-Friends-Linux.tar.gz` | Unpack it, then run `sh "Moddy Friends/moddy-friends.sh"` |

Each holds `moddy-friends.jar` and the launch script that finds a Java your Minecraft already has (below); the macOS and
Linux scripts are executable in the archive. `moddy-friends.jar` is also a release file on its own.

**The downloads are not signed yet** (docs/DECISIONS.md F11), so the first time it is opened the computer warns:

- **Windows** (SmartScreen, "Windows protected your PC"): click **More info**, then **Run anyway**.
- **macOS** (Gatekeeper, "from an unidentified developer"): right-click (or Control-click) `Moddy Friends.command`,
  choose **Open**, then **Open** again. After that a double-click works.

Every file can be checked against the release's `SHA256SUMS`.

## The Java installer (#2)

**The window.** A player double-clicks `Moddy Friends.cmd` (Windows) or `Moddy Friends.command` (macOS), or runs
`sh moddy-friends.sh` (Linux), each next to `moddy-friends.jar`. A window opens with three choices:

- **Host a game**: choose your game (unsupported ones are shown with the reason and cannot be picked), then your Java
  name (checked with Mojang, with your face) and Moddy and Moddy Worlds. It installs with progress and Cancel, then
  gives the invitation link with a Copy button.
- **Join a friend**: paste the link (it is filled in when it is already on the clipboard, or given to the jar as an
  argument), check it (who invited you, what will be installed, about how much to download), then it sets up the
  "Play with ..." profile.
- **Fix my setup**: puts back missing files, or removes friend play from a game.

The window makes the same decisions as the commands, through the same code. It never starts the game. A focus ring is
drawn only when the focus came from the keyboard (Tab, the arrows), and holding Alt underlines each button's shortcut
letter (Alt+letter presses it).

CI opens the real window on Windows, macOS and Linux desktops (the `desktop` job in `.github/workflows/ci.yml`): it
unpacks that system's release download, starts it with its launch script, and drives it with `java.awt.Robot` through
Start, choosing a game, pasting an invitation and checking it, stopping before anything is installed. The driver is
`java/drive/` (a Java agent, built by `java java/Build.java drive`, never part of the installer); its photographs of the
window are the job's `desktop-shots-<os>` artifacts.

**Finding Java without downloading one.** The launch scripts (`launchers/`) look for Java 21 or newer, in this order:

1. the official Minecraft Launcher's own Javas (`runtime/java-runtime-*` in its folder; on Windows also the Microsoft
   Store launcher's and the old installer's folders);
2. Prism Launcher's, CurseForge's and the Modrinth App's Javas;
3. `JAVA_HOME`, then the `PATH`.

A Java too old (Prism's Java 17, say) is skipped. With none, the script says so and points to the terminal installer
(`install.sh`/`install.ps1`), which needs no Java. `java -jar moddy-friends.jar java` lists every Java it can see, in
that order; `MODDY_FRIENDS_WHICH_JAVA=1` makes a script print the one it would use.

`java/` is the same installer rewritten in Java, so a player needs nothing but the Java their Minecraft already has:
one jar, Java 21 bytecode (it runs on Java 21, which Minecraft 1.21.x uses, and on Java 25, which 26.x uses), the JDK's
own libraries only. It has the same commands and flags as `friends.py`, the same rules and the same words, and the two
are interchangeable: each reads, repairs and uninstalls what the other installed (the state file is byte for byte the
same).

```
java -jar moddy-friends.jar host [--instance DIR] [--name NAME] [--no-moddy] [--worlds isle,arena] [--bundle ID] [--yes] [--dry-run]
java -jar moddy-friends.jar join <code or link> [--minecraft-dir DIR] [--yes] [--dry-run]
java -jar moddy-friends.jar repair|uninstall [--instance DIR] [--minecraft-dir DIR] [--yes] [--dry-run]
java -jar moddy-friends.jar invite --decode <code or link>
java -jar moddy-friends.jar java        the Javas on this machine, in the order the launch scripts try them
```

What differs from the Python tool, on purpose:

- **Downloads are cached**, content-addressed by their pinned hash (`~/.cache/moddy-friends`, `~/Library/Caches/moddy-friends`
  or `%LOCALAPPDATA%\moddy-friends\cache`; `MODDY_FRIENDS_CACHE` to move it). A cached file is checked again before
  it is used, and a file is never written anywhere before its hash matches.
- **Only known hosts are reached**, over HTTPS: GitHub (the API, release downloads and the hosts they redirect to),
  `cdn.modrinth.com` and `api.modrinth.com` (the host's other mods), Mojang's hosts (`api.mojang.com`, `sessionserver.mojang.com`, `textures.minecraft.net`,
  `piston-meta`/`piston-data.mojang.com`, `launchermeta`/`launcher.mojang.com`, `resources.download.minecraft.net`,
  `libraries.minecraft.net`) and `maven.neoforged.net`. Anything else, a redirect included, is refused before a
  connection is made.
- **NeoForge's installer runs on the Java running the installer** (Python runs it on the Launcher's Java, which it
  fetches first). The Launcher's Java is still put where the Launcher keeps it, for the game.
- **The Modrinth App's `app.db` is read by the installer's own read-only SQLite reader** (`java/src/moddyfriends/Sqlite.java`,
  from the published file format; the JDK has no SQLite), including rows still in its write-ahead log.

Build and test it with a JDK 21 or newer, from the repository's root (no Gradle, nothing downloaded):

```
java java/Build.java          # compile, test, then java/build/moddy-friends.jar
java java/Build.java test     # the tests only (the cross-tool tests need Python 3.9+, and are skipped without it)
```

## Supported versions

<!-- generated from the newest bundle's summary by moddy_friends/bundle.py summary_markdown(); tests/test_bundle.py
     fails when this section and the bundle disagree -->
From bundle `2026-12-02.2`:

- **Supported:** 1.21.1, 1.21.4, 1.21.8, 1.21.11, 26.1.2, 26.2, 26.3.
- **Not supported, no Essential build for NeoForge:** 1.21.2, 1.21.6, 1.21.9, 1.21.10, 26.1, 26.1.1.
- **Not supported, only an older Essential version (1.4.1.1):** 1.21.3, 1.21.5, 1.21.7.
- **Supported without Moddy** (Moddy has no full release there yet): 1.21.1, 1.21.4.

The installer never offers an unsupported version as if it would work: `host`'s instance picker lists such an
instance with its reason and does not offer it, and `host --instance` or a `join` for one is refused with the same
reason.

## The bundle

`bundles/<date>.<n>.json` pins, for every supported Minecraft version, the exact Essential and Simple Voice Chat files
(Modrinth version id, file, size, sha512), the NeoForge version, Moddy's newest full release and newest pre-release
(sha256), and Moddy Worlds. `python3 tools/pin-bundle.py` writes a new one, resolving the supported versions from
Modrinth (F9); it writes nothing when nothing changed. An invitation names its bundle, so a friend installs exactly
what the host has. Every candidate version it leaves out is recorded with its reason (`unsupported`), and `summary`
groups them for the website. AutoModpack has a reserved, disabled slot (F3: not in V1).

The pins in `bundles/2026-12-02.2.json` (the `2026-12-02.1` file stays, so invitations naming it still work; `.2`
adds `unsupported` and `summary`, and Moddy's newest pre-release for 1.21.8 moved to 1.0.17):

| Minecraft | NeoForge | Essential | Simple Voice Chat | Moddy (full release) | Moddy Worlds |
|---|---|---|---|---|---|
| 1.21.1 | 21.1.268 | 1.5.2 (release) | 2.6.22 (release) | none: the installer says Moddy is not available | none |
| 1.21.4 | 21.4.161 | 1.5.2 (release) | 2.6.22 (release) | none | none |
| 1.21.8 | 21.8.57 | 1.5.2 (release) | 2.6.22 (release) | 1.0.9 | isle 0.1.7, arena 0.1.8 |
| 1.21.11 | 21.11.45 | 1.5.2 (release) | 2.6.22 (release) | 1.0.9 | isle 0.1.6, arena 0.1.6 |
| 26.1.2 | 26.1.2.130 | 1.5.2 (release) | 2.6.22 (release) | 1.0.9 | isle 0.1.6, arena 0.1.6 |
| 26.2 | 26.2.0.95 | 1.5.2 (release) | 2.6.22 (release) | 1.0.9 | isle 0.1.6, arena 0.1.6 |
| 26.3 | 26.3.0.117 | 1.5.2 (release) | 2.6.27 (beta) | 1.0.9 | arena 0.1.6 |

The pin tool needs no GitHub API: when the API does not answer, it lists tags with `git ls-remote`, reads files at a
tag with a shallow git fetch, reads full/pre-release from the release page, and hashes the downloaded jar itself
(`sha256_source: computed`). When even the release page cannot be read, the flag is recorded as `unknown`, never
guessed.

## Known gaps

- **Mods only on CurseForge are not shared** (F12): finding a jar on CurseForge needs an API key players do not have,
  and there is no server to send one through. `host` names those mods, and the friends add them by hand.
- **The website's join page reads v1 codes of up to 1024 characters**; a v2 code (a host with other mods) is longer and
  carries `mods`. Until the page is updated, a v2 link opened there needs the installer itself (`join <link>`).
- **Moddy Worlds' full/pre-release status is `unknown` in `2026-12-02.1` and `2026-12-02.2`**: the session that pinned it could reach
  neither GitHub's API nor the release pages for Moddy-Worlds, so their sha256s were computed from the downloaded jars
  and their status left unknown. `host --worlds` still installs them (they are asked for by name) and says so; Moddy
  itself is never installed from an `unknown` pin. A pin run where the API or the release pages answer fills the flag.
- Tested on Linux (Python 3.9 and 3.13), including a real `join` into a scratch Minecraft folder. macOS and Windows
  run in CI only once the repository is public; nobody has yet run it against a real Prism, Modrinth App or CurseForge
  install, or opened the profile it makes in the real Minecraft Launcher.

## Layout

- `friends.py`, `moddy_friends/`: the installer (Python 3.9+, standard library only).
- `java/`: the Java installer (Java 21 bytecode, JDK only; the window is Swing); `java/Build.java` builds and tests it;
  `launchers/`: the scripts that start it on a Java the computer already has.
- `vendor/mmvu/`: the player installer of [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade)
  (MIT), unchanged; `THIRD_PARTY.md` says which commit and why.
- `bundles/`, `tools/pin-bundle.py`, `tools/release-bundle.py`, `bootstrap/`: the pins, and the release.
- `spike/`: the feasibility spike (M0) checklist; `docs/DECISIONS.md`: the decisions, open and taken.
- Tests: `python3 -m unittest` (fixtures only, no network); `java java/Build.java test` for the Java installer.
- `tools/install-hooks.sh`: **run once per clone.** It turns on the commit and push checks in `tools/git-hooks/`: the
  secret scan (`tools/secret-scan.py`, `tools/secret_patterns.py`), the leak scan (`tools/leak-scan.py`, plus an
  optional forbidden-names list kept outside the repository, `FORBIDDEN_NAMES_FILE`), the licence scan
  (`tools/licence-scan.py`, `tools/licence-rules.json`) and `tools/bundle-check.py` (no jar, zip or binary is ever
  committed). CI runs the same scans over the tree and the history. Never bypass them with `--no-verify`.

Licence: MIT (`LICENSE`).
