**Moddy: Play with Friends @TAG@** (pre-release: not yet promoted for players)

Play modded Minecraft Java Edition (NeoForge) with friends: the host shares an invitation link, and each friend gets a
matching, separate game with the same mods and voice chat. Nothing runs in the background, and it never starts the game.

## Download

| Your computer | Download | Then |
|---|---|---|
| Windows | `Moddy-Friends-Windows.zip` | Unzip it, open the "Moddy Friends" folder, double-click **Moddy Friends.cmd** |
| macOS | `Moddy-Friends-macOS.zip` | Open it, then in the "Moddy Friends" folder right-click **Moddy Friends.command** and choose **Open** |
| Linux | `Moddy-Friends-Linux.tar.gz` | Unpack it, then run `sh "Moddy Friends/moddy-friends.sh"` |

The window needs Java 21 or newer, and uses the one your Minecraft already has (the Minecraft Launcher's own, Prism's,
CurseForge's or the Modrinth App's; then `JAVA_HOME` and the `PATH`). It never downloads a Java. Open the Minecraft
Launcher once if it says it found none.

## These downloads are not signed yet

So the first time you open it, your computer warns you:

- **Windows** (SmartScreen, "Windows protected your PC"): click **More info**, then **Run anyway**.
- **macOS** (Gatekeeper, "cannot be opened because it is from an unidentified developer"): **right-click** (or
  Control-click) `Moddy Friends.command`, choose **Open**, then **Open** again. After that a double-click works.

Check a download against `SHA256SUMS` if you want to be sure it is this release's file.

## What is in this release

- `Moddy-Friends-Windows.zip`: `moddy-friends.jar` and `Moddy Friends.cmd`, which finds a Java and opens the window.
- `Moddy-Friends-macOS.zip`: `moddy-friends.jar`, `Moddy Friends.command` and the `moddy-friends.sh` it runs (both
  executable).
- `Moddy-Friends-Linux.tar.gz`: `moddy-friends.jar` and `moddy-friends.sh` (executable).
- `moddy-friends.jar`: the installer itself; `java -jar moddy-friends.jar` opens the window, and it has the same
  commands as the terminal installer (`host`, `join`, `repair`, `uninstall`, `invite --decode`, `java`).
- `install.sh`, `install.ps1`, `moddy-friends.zip`: the terminal installer, which needs no Java (it fetches a pinned
  portable Python when there is none, and checks `moddy-friends.zip` against the sha256 written into it):
  - `curl -fsSL https://github.com/jivinstev/moddy-friends/releases/download/@TAG@/install.sh | sh -s -- join <code>`
  - `& ([scriptblock]::Create((irm https://github.com/jivinstev/moddy-friends/releases/download/@TAG@/install.ps1))) join <code>`
- `bundle-<id>.json`: the pinned mod sets invitations name (an installer fetches one it does not carry from here).
- `SHA256SUMS`: the sha256 of every file above.

Built from `@SHA@` by `.github/workflows/release.yml`.
