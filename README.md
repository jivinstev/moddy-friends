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
- **A friend** runs `join <code>`: it makes a new, separate Minecraft Launcher profile "Play with <host>", with its own
  game folder, the same Minecraft and NeoForge versions and the same mods. Running it again repairs it.
- Then both open the game, and the host invites the friend in Essential.

## Commands

```
python3 friends.py host [--instance DIR] [--name NAME] [--no-moddy] [--worlds isle,arena] [--bundle ID] [--yes] [--dry-run]
python3 friends.py join <code or link> [--minecraft-dir DIR] [--yes] [--dry-run]
python3 friends.py repair [--instance DIR] [--yes] [--dry-run]
python3 friends.py uninstall [--instance DIR] [--yes] [--dry-run]
python3 friends.py invite --decode <code or link>
```

- `host`: asks which instance (or `--instance`), refuses a Minecraft version the bundle does not cover (naming the
  ones it does), asks for your Java name (or `--name`) and checks it with Mojang, then installs and prints the link.
  `--worlds` adds Moddy Worlds (they need Moddy); `--no-moddy` leaves Moddy out.
- `join`: checks the invitation strictly (format v1, `docs/DECISIONS.md`) and against its bundle before downloading
  anything, installs Minecraft's files, the Launcher's Java and NeoForge (headless, with NeoForge's own installer),
  the mods, and the profile. Close the Minecraft Launcher first: it rewrites its profiles file.
- `repair` puts back any file this installer installed that is missing or changed; `uninstall` moves them to
  `mods-removed-moddy-friends/`. Both read `.moddy-friends.json`, the record this installer keeps in each instance, and
  touch nothing else: not worlds, not settings, not other mods. `uninstall` leaves a guest's launcher profile (delete
  it in the Launcher if you want).

A player will normally run it through the one-line bootstrap, which needs no Python (it fetches a pinned portable one
when there is none) and checks the installer's zip against the sha256 stamped into it:

```
curl -fsSL https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.sh | sh -s -- join <code>
& ([scriptblock]::Create((irm https://github.com/jivinstev/moddy-friends/releases/download/<tag>/install.ps1))) join <code>
```

No release has been published yet. `python3 tools/release-bundle.py --out DIR --tag friends-v<N>` builds one:
`moddy-friends.zip` (deterministic), the stamped `install.sh` and `install.ps1`, every `bundle-<id>.json` and
`SHA256SUMS`.

## The bundle

`bundles/<date>.<n>.json` pins, for every supported Minecraft version, the exact Essential and Simple Voice Chat files
(Modrinth version id, file, size, sha512), the NeoForge version, Moddy's newest full release and newest pre-release
(sha256), and Moddy Worlds. `python3 tools/pin-bundle.py` writes a new one, resolving the supported versions from
Modrinth (F9); it writes nothing when nothing changed. An invitation names its bundle, so a friend installs exactly
what the host has. AutoModpack has a reserved, disabled slot (F3: not in V1).

Supported versions in `bundles/2026-12-02.1.json`:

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

- **Moddy Worlds' full/pre-release status is `unknown` in `2026-12-02.1`**: the session that pinned it could reach
  neither GitHub's API nor the release pages for Moddy-Worlds, so their sha256s were computed from the downloaded jars
  and their status left unknown. `host --worlds` still installs them (they are asked for by name) and says so; Moddy
  itself is never installed from an `unknown` pin. A pin run where the API or the release pages answer fills the flag.
- Tested on Linux (Python 3.9 and 3.13), including a real `join` into a scratch Minecraft folder. macOS and Windows
  run in CI only once the repository is public; nobody has yet run it against a real Prism, Modrinth App or CurseForge
  install, or opened the profile it makes in the real Minecraft Launcher.

## Layout

- `friends.py`, `moddy_friends/`: the installer (Python 3.9+, standard library only).
- `vendor/mmvu/`: the player installer of [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade)
  (MIT), unchanged; `THIRD_PARTY.md` says which commit and why.
- `bundles/`, `tools/pin-bundle.py`, `tools/release-bundle.py`, `bootstrap/`: the pins, and the release.
- `spike/`: the feasibility spike (M0) checklist; `docs/DECISIONS.md`: the decisions, open and taken.
- Tests: `python3 -m unittest` (fixtures only, no network).
- `tools/install-hooks.sh`: **run once per clone.** It turns on the commit and push checks in `tools/git-hooks/`: the
  secret scan (`tools/secret-scan.py`, `tools/secret_patterns.py`), the leak scan (`tools/leak-scan.py`, plus an
  optional forbidden-names list kept outside the repository, `FORBIDDEN_NAMES_FILE`), the licence scan
  (`tools/licence-scan.py`, `tools/licence-rules.json`) and `tools/bundle-check.py` (no jar, zip or binary is ever
  committed). CI runs the same scans over the tree and the history. Never bypass them with `--no-verify`.

Licence: MIT (`LICENSE`).
