# Third-party code

Code written by others that this repository keeps, under a licence on the allow-list (CLAUDE.md). Each file's licence
text travels with it.

| What | Source | Commit | Licence | Why |
|---|---|---|---|---|
| `vendor/mmvu/player-install.py`, `real-install.py`, `install-port.py`, `find-minecraft.py` (copied unchanged) | [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade) `tools/` | `a0741513ce5880634d83bb8e9391d786f4a8c45e` | MIT, Copyright (c) 2026 Jason Hendrickson (`vendor/mmvu/LICENSE`) | Its verified player installer: GitHub release assets and their sha256, placing jars (a same-mod-id jar moved aside), NeoForge's headless install, Mojang's files and Java, an atomic new launcher profile, and where each launcher keeps its instances. `moddy_friends/mmvu.py` loads them. |
| `bootstrap/install.sh`, `bootstrap/install.ps1` (adapted: names, paths, the command they run) | the same repository, `player-install/install.sh`, `install.ps1` | the same | MIT, as above | The one-line bootstrap: find or fetch a pinned portable Python, check the installer zip's sha256, run it. |
| `bootstrap/portable-python.txt` (comments adapted, pins unchanged) | the same repository, `player-install/portable-python.txt` | the same | MIT, as above | The pinned portable Python builds (URLs and sha256s of python-build-standalone and python.org files; those files are downloaded at run time, never kept here). |
| `tools/release-bundle.py` (adapted from `player-install.py`'s `bundle()`) | the same repository, `tools/player-install.py` | the same | MIT, as above | The deterministic release zip and the stamped bootstraps. |

Not kept here, downloaded at install time from their official channels, pinned by version and hash in `bundles/`:
Essential and Simple Voice Chat (Modrinth), Moddy and Moddy Worlds (their GitHub releases), NeoForge
(maven.neoforged.net), Minecraft and its Java runtime (Mojang).
