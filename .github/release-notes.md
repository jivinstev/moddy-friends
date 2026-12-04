**Moddy: Play with Friends @TAG@** (pre-release: not yet promoted for players)

Play modded Minecraft Java Edition (NeoForge) with friends: the host shares an invitation link, and each friend gets a
matching, separate game with the same mods and voice chat. Nothing runs in the background, and it never starts the game.

## Install: paste one line

Copy the line for your computer and paste it. The window opens.

**macOS** (open **Terminal**) and **Linux** (open a terminal):

```
curl -fsSL https://github.com/jivinstev/moddy-friends/releases/download/@TAG@/install.sh | sh
```

**Windows** (open **PowerShell** from the Start menu):

```
& ([scriptblock]::Create((irm https://github.com/jivinstev/moddy-friends/releases/download/@TAG@/install.ps1)))
```

It runs on the Java your Minecraft Launcher already installed (or Prism's, CurseForge's or the Modrinth App's; then
`JAVA_HOME` and the `PATH`) and never downloads a Java. It downloads this release's `moddy-friends.jar` into
`~/.moddy-friends/installer/@TAG@/` (Windows: `%LOCALAPPDATA%\moddy-friends\installer\@TAG@\`), checks its sha256
against the one written into the line's script before anything runs, and opens it. Nothing else stays on your computer:
no shortcut, no app, nothing that keeps running. Paste it again to open the window again.

If it says there is no Java yet: open the Minecraft Launcher and play Minecraft once (it installs the Java), then paste
the line again.

Add a command to skip the window: `... | sh -s -- join <code>` on macOS and Linux, `... join <code>` on Windows (or
`host`, `repair`, `uninstall`, `friends list`). A command works with no Java too: it then runs the same installer in
Python, downloading a pinned portable Python (25-36 MB, removed afterwards) when your computer has none.

## Or download and double-click

| Your computer | Download | Then |
|---|---|---|
| Windows | `Moddy-Friends-Windows.zip` | Unzip it, open the "Moddy Friends" folder, double-click **Moddy Friends.cmd** |
| macOS | `Moddy-Friends-macOS.zip` | Open it, then in the "Moddy Friends" folder double-click **Moddy Friends.command** |
| Linux | `Moddy-Friends-Linux.tar.gz` | Unpack it, then run `sh "Moddy Friends/moddy-friends.sh"` |

These downloads are not signed yet, so the first time you open one your computer stops it:

- **Windows** (SmartScreen, "Windows protected your PC"): click **More info**, then **Run anyway**. If **Smart App
  Control** is on, Windows blocks it with no way past: use the paste line above.
- **macOS 15 (Sequoia) and later**: when it says "Moddy Friends.command" cannot be opened, click **Done**. Open
  **System Settings** > **Privacy & Security**, scroll down to the message about "Moddy Friends.command", click **Open
  Anyway**, enter your password, then **Open Anyway** again. After that a double-click works.
- **macOS 14 and earlier**: **right-click** (or Control-click) `Moddy Friends.command`, choose **Open**, then **Open**
  again. After that a double-click works.

Check a download against `SHA256SUMS` if you want to be sure it is this release's file.

## What is in this release

- `install.sh`, `install.ps1`: the paste line's scripts, with this release's tag and the sha256 of `moddy-friends.jar`
  and `moddy-friends.zip` written in.
- `moddy-friends.jar`: the installer itself; `java -jar moddy-friends.jar` opens the window, and it has the same
  commands as the terminal installer (`host`, `join`, `repair`, `uninstall`, `friends`, `invite --decode`, `java`).
- `Moddy-Friends-Windows.zip`: `moddy-friends.jar` and `Moddy Friends.cmd`, which finds a Java and opens the window.
- `Moddy-Friends-macOS.zip`: `moddy-friends.jar`, `Moddy Friends.command` and the `moddy-friends.sh` it runs (both
  executable).
- `Moddy-Friends-Linux.tar.gz`: `moddy-friends.jar` and `moddy-friends.sh` (executable).
- `moddy-friends.zip`: the same installer in Python (`friends.py`), which the paste line runs for a command when there
  is no Java.
- `bundle-<id>.json`: the pinned mod sets invitations name (an installer fetches one it does not carry from here).
- `SHA256SUMS`: the sha256 of every file above.

Built from `@SHA@` by `.github/workflows/release.yml`.
