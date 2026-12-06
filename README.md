# Moddy: Play with Friends (experimental)

**Status: experiment, not released, nothing here is supported yet.**

Goal: make playing modded Minecraft Java Edition (NeoForge) with friends close to as easy as vanilla. The host keeps
their own instance, shares an invitation link, and each friend gets a matching, isolated instance with the same mods,
plus voice chat, without port forwarding.

It does not build a launcher, a relay, a voice system or a background service. The connection comes from
[e4all](https://modrinth.com/mod/e4all) (Open to LAN reachable by friends over the internet), voice from
[Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat), and the host's other mods and settings reach the
friends through [AutoModpack](https://modrinth.com/mod/automodpack), all downloaded from Modrinth at install time and
never bundled here (`docs/DECISIONS.md` F13, F17). Who may join is the host's **friends list** (F15), kept by this
installer and read by Moddy Friends, our own small mod (F16; released for every version Play with friends supports, F21). Moddy (the wish watch) is added by
default, from its GitHub releases. The installer never starts the game, never handles an account token and runs
nothing in the background.

## What it does

One installer, three ways to play (#22): **Let friends join my game** (`host`), **Join a friend's game** (`join`) and
**Just install Moddy** (`solo`).

- **The host** runs `host`: it finds the host's NeoForge instances (the official Minecraft Launcher, Prism/MultiMC,
  the Modrinth App, CurseForge), or, when there is none it can host from (or with `--new-game`), makes a new game for
  the host: NeoForge in a new launcher profile "Play with friends" with its own game folder
  (`<.minecraft>/instances/moddy-host-<mc>`, the newest Minecraft Play with friends supports, or `--mc`). It adds the
  pinned mods for that game's Minecraft version to its `mods/` folder
  (other mods stay; an older copy of one of these mods is moved to `mods-replaced/`), writes two settings files, looks
  up the host's Java name, and prints an invitation link:
  - `config/e4all/e4all.toml`: `offlineMode = false` (Online Mode on: only real Minecraft accounts can join, F14) and
    `welcomeShown = true`. Only those two keys are the installer's; every other line of an existing file stays as it is.
  - `automodpack/server.conf`, only when the instance has none: AutoModpack's own factory pack with two changes,
    `auto-exclude-server-side-mods: DISABLED`, so every jar in the host's `mods/` (e4all and Simple Voice Chat
    included) reaches the friends, and `exclude` leaves out Moddy Friends, Moddy and every Moddy World
    (`mods/moddyfriends*.jar`, `mods/moddingfromamod-*.jar`, `mods/moddy<world>-*.jar`): each friend's own install has
    them (F29). A file already there is the host's: only those exclusions are added.
  - `automodpack/client.conf` (the host's and every friend's): `pinned-mod-ids` with `moddyfriends`, `moddingfromamod`
    and each World's id, so AutoModpack keeps each player's own copies in `mods/` and loads them. A file already there
    gets only those ids.
- **The friends list.** `friends add NAME` (or **Your friends** in the window) adds a friend by their Java name, once
  Mojang confirms it; only the friends on the list can join the games the host opens (F15). One file per computer user,
  shared with the game: `%APPDATA%\moddy-friends\friends.json` (Windows),
  `~/Library/Application Support/moddy-friends/friends.json` (macOS), `$XDG_DATA_HOME/moddy-friends/friends.json`
  (Linux; default `~/.local/share/moddy-friends/friends.json`). The installer re-reads the file and changes only the
  entry it adds or removes, writes atomically, and never overwrites a file it cannot read (it says so).
- **A friend** runs `join <code>`: it makes a new, separate Minecraft Launcher profile "Play with <host>", with its own
  game folder, the same Minecraft and NeoForge versions, and the mods that connect it to the host: e4all, Simple Voice
  Chat, AutoModpack, and Moddy and Moddy Worlds when the invitation names them. Running it again repairs it.
- **The host's other mods come through AutoModpack**, on the friend's first join: it fetches the host's mods and
  settings into that profile's own game folder and restarts the game once. **AutoModpack never touches the player's own
  game**: each host gets its own isolated profile (F4), and AutoModpack's changes stay there. When the host's mods
  change, the friend gets them on the next join, with no new link.
- **Moddy and Moddy Worlds never come through AutoModpack** (F29): each player plays with the Moddy and Worlds their
  own install put in, at the versions their own bundle pins, so a friend on an older or newer Moddy still joins, and
  AutoModpack shows no "not found on Modrinth or CurseForge" warning for them (the host's jars are GitHub releases).
  A friend who joined a host before this change may have had their own Moddy moved out of `mods/` by AutoModpack:
  **Fix my setup** (`repair`), or `join` with the link again, puts it back.
- Then the host opens a world to LAN, e4all puts an address in the chat, and the friend joins it (Multiplayer, Direct
  Connection). The address is new every session.
- **Just Moddy** (`solo`): NeoForge and Moddy only, no multiplayer mods (no e4all, Simple Voice Chat, AutoModpack or
  Moddy Friends), in a new launcher profile "Moddy" with its own game folder (`<.minecraft>/instances/moddy-solo-<mc>`).
  It covers more Minecraft versions than Play with friends (the bundle's `solo`, below), and lives beside a later
  friends install: `host` never offers or touches the Just Moddy profile, and `join` makes its own profile.

## Commands

The installer is one jar, `moddy-friends.jar` (`java/`; F22). With no command it opens its window (below); with one it
runs that command in the terminal:

```
java -jar moddy-friends.jar host [--instance DIR | --new-game [--mc VERSION]] [--name NAME] [--no-moddy] [--worlds isle,arena] [--bundle ID] [--yes] [--dry-run]
java -jar moddy-friends.jar join <code or link> [--minecraft-dir DIR] [--yes] [--dry-run]
java -jar moddy-friends.jar solo [--mc VERSION] [--bundle ID] [--minecraft-dir DIR] [--yes] [--dry-run]
java -jar moddy-friends.jar repair|uninstall [--instance DIR] [--minecraft-dir DIR] [--yes] [--dry-run]
java -jar moddy-friends.jar invite --decode <code or link>
java -jar moddy-friends.jar friends list | add NAME | remove NAME
java -jar moddy-friends.jar java        the Javas on this machine, in the order the launch scripts try them
```

- `host`: asks which game (or `--instance`; the list ends with a new game made for you, and with no game it can host
  from it makes that new one, saying so), refuses a Minecraft version the bundle does not cover (with the
  reason, naming the ones it does), asks for your Java name (or `--name`) and checks it with Mojang, then installs,
  writes the two settings files and prints the link. `--dry-run` prints the link it would produce, labelled as a dry
  run, and writes nothing. `--worlds` adds Moddy Worlds (they need Moddy); `--no-moddy` leaves Moddy out.
- `join <code>` with nothing else, where there is a display, opens the window straight at the invitation's
  confirmation (who invited you, their Minecraft, NeoForge and Moddy, what will be set up, one button); with `--yes`,
  `--dry-run`, or no display it runs in the terminal. Either way the code is untrusted text: a malformed or hostile
  one is refused before anything is written or fetched.
- `join`: checks the invitation strictly (formats v1 and v2, `docs/DECISIONS.md`) and against its bundle before downloading
  anything, installs Minecraft's files, the Launcher's Java and NeoForge (headless, with NeoForge's own installer),
  the mods, and the profile. Close the Minecraft Launcher first: it rewrites its profiles file. An older v2 link (one
  that lists the host's other mods, F12) still reads; those mods now come through AutoModpack instead.
- `repair` puts back any file this installer installed that is missing or changed, the two e4all keys, and the
  AutoModpack file it wrote; `uninstall` moves the jars to `mods-removed-moddy-friends/`, moves back into `mods/` any jar
  `host` or `join` had moved to `mods-replaced/` (recorded in the state file; an install recorded before that was kept
  says it has no record and puts nothing back), and deletes a settings file it made only when nothing has changed it
  since. Both read `.moddy-friends.json`, the record this installer keeps in each instance, and touch nothing else: not
  worlds, not other settings, not other mods. `uninstall` leaves a guest's launcher profile (delete it in the Launcher
  if you want).
- `--bundle ID` (`host`, `solo`) installs that published bundle rather than the current one (F27).
- `solo`: asks which Minecraft version (or `--mc`; Enter takes the newest one that also has Play with friends), then
  installs NeoForge, Moddy and the profile "Moddy". Running it again repairs it; `repair` and `uninstall` cover it.
- `friends`: `list` prints the list and where it is kept; `add NAME` checks the name with Mojang and stores the account
  id (a friend who changed their name is updated, not added twice); `remove NAME` (or the account id) takes a friend
  off. At most 200 friends.

A player normally runs it through the paste line (below), which runs the jar on the Java the Minecraft Launcher
already installed, checked against the jar's sha256 stamped into the bootstrap:

```
curl -fsSL https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.sh | sh -s -- join <code>
& ([scriptblock]::Create((irm https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.ps1))) join <code>
```

`python3 tools/release-bundle.py --out DIR --tag v<X.Y.Z> --jar java/build/moddy-friends.jar` builds a release's
files: the stamped `install.sh` and `install.ps1` (the tag and the jar's sha256), every committed `bundle-<id>.json` (the
installer reads bundles from the `bundles` release, F27; these copies keep older invitations working), the jar and
its downloads per system (below), and `SHA256SUMS`. A release is cut by
`.github/workflows/release.yml` from a tag `v<X.Y.Z>` on `main` (push the tag, or run the workflow with it): it builds
and tests the jar on Temurin 21, builds those files and publishes them as a GitHub **pre-release**. Then the **release
check** (`.github/workflows/release-check.yml`, F28) runs on that pre-release's own published files: the window both ways
(the download and the paste line from the release's URL) on Windows, macOS and Linux desktops, a real headless Just
Moddy install of 1.21.8 with the released jar on the same three systems (`tools/release-check.py verify-install`), and
the friends end-to-end smoke (tier 1) with the released jar. When every check is green it **promotes the release by
itself**: a full release and the latest, with a line in its notes saying the release check signed it off and linking
its run; until then `releases/latest/download/...` links do not reach it (they resolve full releases only). A red check
promotes nothing and opens or updates the one `release-red` issue, which a later passing check closes. Run the release
workflow with `hold = true` to release without the automatic promotion (to try it first), and promote by hand with
`promote = v<X.Y.Z>`, `played_by = <login>`. Run `release-check.yml` with `tag = v<X.Y.Z>` (and `hold`) to check an
existing release, building nothing.

## Install: paste one line

Copy the line for your computer, from the release's notes (they name its tag), and paste it:

- **macOS** (Terminal) and **Linux** (a terminal):
  `curl -fsSL https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.sh | sh`
- **Windows** (PowerShell, from the Start menu):
  `& ([scriptblock]::Create((irm https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.ps1)))`

The window opens. Nothing asks for permission, because nothing new is opened from a download:

- `curl` and PowerShell's `irm` do not mark what they download (no quarantine attribute, no Mark of the Web), and a
  script pasted into a terminal is never checked by Gatekeeper or SmartScreen.
- The only program that runs is the Java the Minecraft Launcher already installed, which runs the game every day. The
  bootstrap finds it in the launch scripts' order (below), downloads this release's `moddy-friends.jar` into
  `~/.moddy-friends/installer/<tag>/` (Windows: `%LOCALAPPDATA%\moddy-friends\installer\<tag>\`), checks its sha256
  against the one written into the bootstrap before anything runs, and starts it (on Windows with `javaw`, so no
  console window; on macOS the Dock says "Moddy Friends").
- Nothing else stays on the computer: no shortcut, no app, no Start-menu or Applications entry, nothing that keeps
  running. Paste it again to open the window again.

Add `join <code>` after it to open the window straight at a friend's invitation: `... | sh -s -- join <code>`, or
`... join <code>` on Windows (an invitation's page shows that line). Any other command runs in the terminal instead of
the window: `solo`, `host`, `repair`, `uninstall`, `friends list`, or `join <code> --yes`. With no Java 21 or newer, the line says to open the Minecraft Launcher and play
Minecraft once (it installs the Java), then paste it again; the same with a command.

## Or download and double-click (the fallback)

From the [releases](https://github.com/jivinstev/moddy-friends/releases), take the download for your computer:

| Your computer | Download | Then |
|---|---|---|
| Windows | `Moddy-Friends-Windows.zip` | Unzip it, open the "Moddy Friends" folder, double-click **Moddy Friends.cmd** |
| macOS | `Moddy-Friends-macOS.zip` | Open it, then in the "Moddy Friends" folder double-click **Moddy Friends.command** (see below) |
| Linux | `Moddy-Friends-Linux.tar.gz` | Unpack it, then run `sh "Moddy Friends/moddy-friends.sh"` |

Each holds `moddy-friends.jar` and the launch script that finds a Java your Minecraft already has (below); the macOS and
Linux scripts are executable in the archive. `moddy-friends.jar` is also a release file on its own.

**These downloads are not signed** (docs/DECISIONS.md F11), and a browser marks every download as from the internet,
so the first time one is opened the computer stops it:

- **Windows** (SmartScreen, "Windows protected your PC"): click **More info**, then **Run anyway**. With **Smart App
  Control** on (some new Windows 11 computers), an unsigned file is blocked with no way past: use the paste line.
- **macOS 15 (Sequoia) and later**: double-click `Moddy Friends.command`; when it says it cannot be opened, click
  **Done**. Open **System Settings** > **Privacy & Security**, scroll down to the message about "Moddy Friends.command",
  click **Open Anyway**, enter your password, then **Open Anyway** again. After that a double-click works.
- **macOS 14 and earlier**: right-click (or Control-click) `Moddy Friends.command`, choose **Open**, then **Open**
  again. After that a double-click works.

Every file can be checked against the release's `SHA256SUMS`.

## The Java installer (#2)

**The window.** A player pastes the line (above), or double-clicks `Moddy Friends.cmd` (Windows) or `Moddy
Friends.command` (macOS), or runs `sh moddy-friends.sh` (Linux), each next to `moddy-friends.jar`. A window opens with
three choices, and two smaller buttons below them (**Your friends**, **Fix my setup**):

- **Let friends join my game**: choose your game (unsupported ones are shown with the reason and cannot be picked; the
  list offers a new game made for you, chosen at once when there is no game to host from), then your Java
  name (checked with Mojang, with your face) and Moddy and Moddy Worlds. It installs with progress and Cancel, then
  gives the invitation link with a Copy button and what to do next (add your friends, Open to LAN, send the address).
- **Join a friend's game**: paste the invite (it is filled in when a valid one is already on the clipboard), check it
  (who invited you, what will be installed, about how much to download), then it sets up the "Play with ..." profile.
  Given an invite (`join <code>`, or a link as the only argument), the window opens at the check.
- **Just install Moddy**: choose a Minecraft version (the ones that also have Play with friends first), then it sets
  up the profile "Moddy" with progress and Cancel.
- **Your friends**: the friends list, with each friend's face. Type a name: it is checked with Mojang as you type
  (Checking…, Found, No Java account has this name, Mojang's name check could not be reached, 3 to 16 letters, digits
  or _), and **Add** puts it on the list; choose a friend and press **Remove** to take them off. The same file and the
  same words as `friends`.
- **Fix my setup**: puts back missing files, or removes friend play from a game.

The window makes the same decisions as the commands, through the same code. It never starts the game. A focus ring is
drawn only when the focus came from the keyboard (Tab, the arrows), and holding Alt underlines each button's shortcut
letter (Alt+letter presses it).

CI opens the real window on Windows, macOS and Linux desktops (the `desktop` job in `.github/workflows/ci.yml`), two
ways: it unpacks that system's release download and starts it with its launch script, and it pastes the line itself
(the stamped bootstrap fetched by curl or irm, with a Java where the Minecraft Launcher keeps its own, checking on
macOS that the kept jar has no quarantine attribute). Each time it drives the window with `java.awt.Robot` through
Start, choosing a game, Just Moddy's version choice, pasting an invitation and checking it, stopping before anything is
installed. The driver is
`java/drive/` (a Java agent, built by `java java/Build.java drive`, never part of the installer); its photographs of the
window are the job's `desktop-shots-<os>-<via>` artifacts.

**Finding Java without downloading one.** The launch scripts (`launchers/`) and the paste line (`bootstrap/`) look for
Java 21 or newer, in this order:

1. the official Minecraft Launcher's own Javas (`runtime/java-runtime-*` in its folder; on Windows also the Microsoft
   Store launcher's and the old installer's folders);
2. Prism Launcher's, CurseForge's and the Modrinth App's Javas;
3. `JAVA_HOME`, then the `PATH` (on a Mac, `/usr/bin/java` only when a Java is installed: without one it is a stub
   that opens a dialog).

A Java too old (Prism's Java 17, say) is skipped; within one folder the newest wins. The folders are written once, in
`launchers/java-places.txt`: `python3 tools/java-places.py` writes them into `moddy-friends.sh`, `Moddy Friends.cmd`,
`install.sh` and `install.ps1` (the two POSIX scripts share one finder, `launchers/find-java.sh.in`), the tests fail
when a copy is stale, and the jar reads the file itself. With no Java, the launch script says so and points to the
paste line. `java -jar moddy-friends.jar java` lists every Java it can see, in that order; `MODDY_FRIENDS_WHICH_JAVA=1`
makes a launch script or the paste line print the one it would use.

`java/` is the installer, so a player needs nothing but the Java their Minecraft already has: one jar, Java 21 bytecode
(it runs on Java 21, which Minecraft 1.21.x uses, and on Java 25, which 26.x uses), the JDK's own libraries only. It
was first written beside a Python installer, `friends.py`, which it replaced (F22); it still reads, repairs and
uninstalls what that one installed (`tests/fixtures/state/`).

How it works, beyond the commands above:

- **Downloads are cached**, content-addressed by their pinned hash (`~/.cache/moddy-friends`, `~/Library/Caches/moddy-friends`
  or `%LOCALAPPDATA%\moddy-friends\cache`; `MODDY_FRIENDS_CACHE` to move it). A cached file is checked again before
  it is used, and a file is never written anywhere before its hash matches.
- **Only known hosts are reached**, over HTTPS: GitHub (the API, release downloads and the hosts they redirect to),
  `cdn.modrinth.com` (the bundle's mods), Mojang's hosts (`api.mojang.com`, `sessionserver.mojang.com`,
  `textures.minecraft.net`, `piston-meta`/`piston-data.mojang.com`, `launchermeta`/`launcher.mojang.com`,
  `resources.download.minecraft.net`, `libraries.minecraft.net`) and `maven.neoforged.net`. Anything else, a redirect
  included, is refused before a connection is made. (`api.modrinth.com` left the list with F17: nothing looks a mod up
  on Modrinth any more.)
- **NeoForge's installer runs on the Java running the installer**. The Launcher's Java is still put where the Launcher keeps it, for the game.
- **The Modrinth App's `app.db` is read by the installer's own read-only SQLite reader** (`java/src/moddyfriends/Sqlite.java`,
  from the published file format; the JDK has no SQLite), including rows still in its write-ahead log.

Build and test it with a JDK 21 or newer, from the repository's root (no Gradle, nothing downloaded):

```
java java/Build.java          # compile, test, then java/build/moddy-friends.jar
java java/Build.java test     # the tests only (one makes a SQLite fixture with Python 3.9+, and is skipped without it)
```

## Supported versions

<!-- generated from the newest committed bundle's summary by moddy_friends/bundle.py summary_markdown();
     tests/test_bundle.py fails when this section and the bundle disagree. The follow workflow (F27) may have published
     a newer bundle that moves only Moddy, Moddy Worlds or NeoForge pins: current.json on the `bundles` release -->
From bundle `2026-12-05.4`:

- **Play with friends:** 1.21.1, 1.21.4, 1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3.
- **Not with friends, no AutoModpack 5.0.0-rc.7 build for NeoForge:** 1.21.3.
- **Supported without Moddy** (Moddy has no full release there yet): 1.21.1, 1.21.4, 1.21.5.
- **Just Moddy** (NeoForge and Moddy, no multiplayer mods): 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3.

The installer never offers an unsupported version as if it would work: `host`'s instance picker lists such an
instance with its reason and does not offer it, and `host --instance` or a `join` for one is refused with the same
reason. A Minecraft version NeoForge only ever had a test (beta) version for (the bundle's `beta_only`) is not listed
anywhere: no picker offers it, and a game already on one is shown greyed with one line saying so (F24).

## The bundle

`bundles/<date>.<n>.json` pins, for every supported Minecraft version, the exact e4all, Simple Voice Chat and
AutoModpack files (Modrinth version id, file, size, sha512), the NeoForge version, Moddy's newest full release and newest
pre-release (sha256), and Moddy Worlds. `python3 tools/pin-bundle.py` writes a new one, resolving the supported versions
from Modrinth (F9): a version is supported when all three have a NeoForge build for it (a `release`, else a `beta`;
e4all's Android builds are skipped). AutoModpack is pinned to one version, 5.0.0-rc.7 (F17: the one tested through
e4all, and a beta), recorded with its reason in the bundle's `mods`. The tool writes nothing when nothing changed. An
invitation names its bundle, so a friend installs exactly what the host has. Every candidate version it leaves out is
recorded with its reason (`unsupported`), and `summary` groups them for the website. `moddyfriends` (Moddy Friends, F16)
comes from this repository's own releases (tag `moddyfriends-<ver>-mc<mc>`; jar `moddyfriends-<mc>-<ver>.jar` from the version
ladder's Port CI, or `moddyfriends-<ver>+mc<mc>.jar` from the interim workflow): the pin tool takes **full releases only**, hashes the jar (sha512) and leaves out every version without one ("Moddy Friends is
not released for this version yet"); while it has no release at all it stays a disabled slot. `--interim` also takes a
pre-release, and the bundle then says so in its `interim` field; `--hold KEY=VERSION` keeps a Modrinth mod at one
version (with the reason). The installers download Moddy Friends like any other pin, check its sha512, record it in
the state file, and repair and uninstall it.

**Where the installer gets the bundle (F27).** The jar carries no bundle. When it runs, `host` and `solo` read
`current.json` from this repository's rolling pre-release `bundles`
(`https://github.com/jivinstev/moddy-friends/releases/download/bundles/current.json`, a plain download, not GitHub's
API), and `join` fetches the bundle its invitation names, `bundle-<id>.json`, from the same release (older ones also
from the installer releases that carried them). There is no built-in copy to fall back on: without the download it says
it needs the internet. A bundle written for a newer installer (a higher `schema`) is refused with words saying to
download the newest installer from the site. Every `bundle-<id>.json` ever published stays on that release, never
deleted or replaced, because invitations name them.

**Following Moddy and Moddy Worlds (F27).** `.github/workflows/follow.yml` runs every hour with no person and no model
(`tools/follow.py`): `pin-bundle.py --follow <newest bundle>` moves Moddy and Moddy Worlds to their newest **full**
releases (and NeoForge with Moddy), holding Moddy Friends, every multiplayer mod and the set of versions exactly; a
pre-release is never followed (`--take` stays the maintainer's). If only those pins moved, it runs the pin check
(`pin-check.yml`, F26) in the same run, and only when that is green uploads `bundle-<id>.json` and makes it
`current.json`. It commits nothing (`main` takes pull requests only), so `bundles/` and the "Supported versions" section
above follow the newest **committed** bundle and can lag `current.json` until the next pull request adds one; the
follow, the pin check and `pin-bundle.py` read a published bundle the checkout lacks from the release. Anything else publishes nothing and
opens or updates the one `follow-red` issue (it closes itself on the next good run). A bundle a person merges is
published by the next run if it only moves pins; one that changes how friends connect waits for its end-to-end test
and then **Actions > follow > Run workflow, publish_committed** (which is also how the first `current.json` is made).
A weekly run keeps GitHub from disabling the schedule after 60 days without activity.

**The interim bundles, `bundles/2026-12-04.2.json` to `2026-12-05.2.json` (F21).** Since `2026-12-05.3` every supported
version pins the version ladder's full release of Moddy Friends 0.2.0, each one checked by the end-to-end tests with
the stand-in and with real accounts before it was promoted. Before that, players kept the 1.21.8 that works today until the version
ladder's full releases replace it: Moddy Friends 0.1.0 for 1.21.8, the pre-release `moddyfriends-0.1.0-mc1.21.8` built
from the branch `stable-1.21.8` by an interim workflow (both retired on 2026-12-05; the pre-release stays, because
invitations from installer v0.4.0 and v0.4.1 name it), is pinned for **1.21.8 only**,
with e4all held at 2.5.5 (the version it was tested with; `pin-bundle.py --interim --hold e4all=2.5.5-neoforge`). Every
other version is unsupported until Moddy Friends is released for it: without the mod, a host's game has no join rule
(F15). It is the one bundle that pins a pre-release, and its `interim` field says so; `host` and `join` print a note.

The pins in `bundles/2026-12-04.1.json`, the last bundle before the interim one (the `2026-12-02.*` files stay, so invitations naming them still work; they pin
Essential, which this installer no longer installs as the transport):

| Minecraft | NeoForge | e4all | Simple Voice Chat | AutoModpack | Moddy (full release) |
|---|---|---|---|---|---|
| 1.21.1 | 21.1.268 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | none: the installer says Moddy is not available |
| 1.21.4 | 21.4.161 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | none |
| 1.21.5 | 21.5.101 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | none |
| 1.21.6 | 21.6.20-beta | 2.5.5 (release) | 2.5.32 (beta) | 5.0.0-rc.7 (beta) | none |
| 1.21.7 | 21.7.25-beta | 2.5.5 (release) | 2.5.34 (release) | 5.0.0-rc.7 (beta) | none |
| 1.21.8 | 21.8.57 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | 1.0.9 |
| 1.21.10 | 21.10.64 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | 1.0.9 |
| 1.21.11 | 21.11.45 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | 1.0.9 |
| 26.1 | 26.1.0.19-beta | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | none |
| 26.1.1 | 26.1.1.15-beta | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | none |
| 26.1.2 | 26.1.2.130 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | 1.0.9 |
| 26.2 | 26.2.0.95 | 2.5.5 (release) | 2.6.22 (release) | 5.0.0-rc.7 (beta) | 1.0.9 |
| 26.3 | 26.3.0.117 | 2.5.5 (release) | 2.6.27 (beta) | 5.0.0-rc.7 (beta) | 1.0.9 |

The pin tool needs no GitHub API: when the API does not answer, it lists tags with `git ls-remote`, reads files at a
tag with a shallow git fetch, reads full/pre-release from the release page, and hashes the downloaded jar itself
(`sha256_source: computed`). When even the release page cannot be read, the flag is recorded as `unknown`, never
guessed.

## Known gaps

- **An invitation naming an older bundle** installs that bundle's set: from `2026-12-04.2` to `2026-12-05.2` that is
  Moddy Friends on 1.21.8 alone, and before them no Moddy Friends, so there the host's game does not check the friends
  list.
- **The installer needs the internet to read the current bundle** (F27): it carries none of its own, so with
  GitHub unreachable it stops and says so rather than installing an old set.
- **The address is new every session** (e4all; F13): the host sends it each time. A friend's profile and mods stay.
- **AutoModpack 5.0.0-rc.7 is a beta**, the version tested through e4all; on a first join it restarts the friend's
  game once.
- **The website's join page reads v1 codes of up to 1024 characters**; every new invitation is v1 again (F17). An older
  v2 link (F12) opened there needs the installer itself (`join <link>`).
- **Moddy Worlds' full/pre-release status is `unknown` in `2026-12-02.1` and `2026-12-02.2`**: the session that pinned it could reach
  neither GitHub's API nor the release pages for Moddy-Worlds, so their sha256s were computed from the downloaded jars
  and their status left unknown. `host --worlds` still installs them (they are asked for by name) and says so; Moddy
  itself is never installed from an `unknown` pin. A pin run where the API or the release pages answer fills the flag.
- Tested on Linux, including a real `join` into a scratch Minecraft folder. macOS and Windows
  run in CI only once the repository is public; nobody has yet run it against a real Prism, Modrinth App or CurseForge
  install, or opened the profile it makes in the real Minecraft Launcher.

## Layout

- `java/`: the installer (Java 21 bytecode, JDK only; the window is Swing); `java/Build.java` builds and tests it;
  `launchers/`: the scripts that start it on a Java the computer already has.
- `moddy_friends/`: the Python modules the tools and the end-to-end tests share (Python 3.9+, standard library only):
  `bundle.py` and `invite.py` (the bundle schema and the invitation format), `mmvu.py` and `net.py`.
- `vendor/mmvu/`: the player installer of [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade)
  (MIT), unchanged, which the end-to-end tests use to set up real games; `THIRD_PARTY.md` says which commit and why.
- `bundles/`, `tools/pin-bundle.py`, `tools/release-bundle.py`, `bootstrap/`: the pins, and the release;
  `tools/follow.py` and `.github/workflows/follow.yml`: following Moddy's and Moddy Worlds' full releases (F27);
  `launchers/java-places.txt` and `tools/java-places.py`: where the scripts look for a Java.
- `spike/`: the feasibility spike (M0) checklist; `docs/DECISIONS.md`: the decisions, open and taken;
  `docs/FRIENDS_MOD_PLAN.md`: the plan for e4all with a friends list.
- Tests: `java java/Build.java test` for the installer; `python3 -m unittest` for the tools and the bootstrap (fixtures
  only, no network). The installer's cases live in `tests/fixtures/`.
- `tools/install-hooks.sh`: **run once per clone.** It turns on the commit and push checks in `tools/git-hooks/`: the
  secret scan (`tools/secret-scan.py`, `tools/secret_patterns.py`), the leak scan (`tools/leak-scan.py`, plus an
  optional forbidden-names list kept outside the repository, `FORBIDDEN_NAMES_FILE`), the licence scan
  (`tools/licence-scan.py`, `tools/licence-rules.json`) and `tools/bundle-check.py` (no jar, zip or binary is ever
  committed). CI runs the same scans over the tree and the history. Never bypass them with `--no-verify`.

Licence: MIT (`LICENSE`).
