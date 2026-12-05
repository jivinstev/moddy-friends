# End-to-end install tests

Real downloads, real launcher folders, a real game booted. Not part of `python3 -m unittest` (no network there); run
each stage by hand on a Linux machine with network access. Each stage is rerunnable and writes its output under
`$E2E_WORK` (default `tests/e2e/install/out/`, gitignored): game files, jars, logs, `results.json` per stage, and
screenshots in `shots/`.

**The offline test launch lives here only.** `e2e_common.boot` starts a game folder the installer made with an
offline test user under Xvfb, through the vendored mc-mod-version-upgrade launch code. That is a test harness: the
installer itself never starts the game and never uses offline mode (`CLAUDE.md`).

**One game at a time.** Every game or launcher start, and every `join` (NeoForge's installer runs Java), holds
`/tmp/mc-client.lock` (`flock`), so tests sharing a machine never run two games at once.

Needs: Python 3.9+, `Xvfb` and ImageMagick's `import` (screenshots), `libegl1 libegl-mesa0` for 26.3+ (SDL under
Xvfb), Node with Playwright (stage 3), Docker (stage 4), PowerShell 7 (stage 4, optional), `libsecret-1-0` (stage 5).

| stage | command | proves |
|---|---|---|
| 1 boot matrix | `python3 tests/e2e/install/stage1_boot_matrix.py [--versions 1.21.8,26.3] [--quickplay]` | For each bundle version: a real `join <code>` (generated invitation: the bundle's NeoForge and Moddy full release, or none) into one scratch official-launcher folder; then the files the Launcher fetches on first Play (`ensure_game(full=True)`); then an offline boot of the profile's game folder. Pass = title screen, no crash report, and `e4all`, `voicechat`, `automodpack` (and `moddingfromamod` where pinned) loaded. Times and sizes per step. |
| 2 layouts | `python3 tests/e2e/install/stage2_layouts.py [--only prism,join]` | `host` (found by discovery under a scratch HOME) on realistic CurseForge, Prism, Modrinth App (`profile.json`, and `app.db`) and official-launcher instances of 1.21.8 that already hold real third-party jars, a world, `options.txt` and `config/`: our jars added, every other byte unchanged, state file right, a rerun changes nothing, `repair` restores exactly a deleted and a junked jar, `uninstall` moves out only ours. Then `join` into an official folder whose `launcher_profiles.json` has other profiles and settings: only our profile is added. Uses Mojang's public name lookup (`--name`, default a well-known public account; nothing signs in). |
| 3 site chain | `SITE_DIST=<the PlayModdy site build> python3 tests/e2e/install/stage3_site_chain.py` | A real `host` prints a link; its origin is rewritten to a local server of the site build; headless Chromium (`stage3_page.js`) opens it; the Linux command the page shows is run (the `curl … \| sh -s --` part replaced by `java -jar moddy-friends.jar`, since no release exists; no `--yes`, the question answered on a pseudo-terminal); the guest matches the host's Minecraft, NeoForge, Moddy and jars. Screenshot of the page. |
| 4 bootstrap | `tests/e2e/install/stage4_bootstrap_docker.sh` | The jar and a release built by `tools/release-bundle.py`, served locally. In a clean container with no Java (`E2E_IMAGE`, default `ubuntu:24.04`), `curl … install.sh \| sh -s -- …` with no arguments, `--help` and `join --dry-run` each print the one line (play Minecraft once) and download nothing. In one with a Java 21 (`E2E_JAVA_IMAGE`, default `eclipse-temurin:21-jre`) it runs the jar for `--help` and `join --dry-run`, and refuses a jar whose sha256 is not the stamped one. `MODDY_FRIENDS_JAR` (the bootstrap's test hook) points at the served jar. |
| 4 PowerShell | `PWSH=… tests/e2e/install/stage4_bootstrap_pwsh.sh` | `install.ps1` in the player's form (`irm` + scriptblock) under PowerShell 7 on Linux, as far as it goes; where Windows-only assumptions stop it. |
| 5 launcher | `python3 tests/e2e/install/stage5_official_launcher.py [--mcdir DIR]` | Mojang's Linux launcher opened on the folder stage 1's joins wrote, never signed in: screenshots of what it shows before login. |

Test-environment adaptations (each script says which): stage 4 passes the machine's HTTPS proxy and its CA into the
container and uses `--network host`; stage 5 fetches the launcher from Mojang's update channel when Mojang's tarball
host cannot be reached.
