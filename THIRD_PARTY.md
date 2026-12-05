# Third-party code

Code written by others that this repository keeps, under a licence on the allow-list (CLAUDE.md). Each file's licence
text travels with it.

| What | Source | Commit | Licence | Why |
|---|---|---|---|---|
| `vendor/mmvu/*` (`player-install.py`, `real-install.py`, `install-port.py`, `find-minecraft.py` copied unchanged; with its `LICENSE` and a `README.md` saying where they came from) | [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade) `tools/` | `a0741513ce5880634d83bb8e9391d786f4a8c45e` | MIT (`vendor/mmvu/LICENSE`, Jason Hendrickson's notice) | Its verified player installer: GitHub release assets and their sha256, placing jars (a same-mod-id jar moved aside), NeoForge's headless install, Mojang's files and Java, an atomic new launcher profile, and where each launcher keeps its instances. `moddy_friends/mmvu.py` loads them for the end-to-end tests. |
| `bootstrap/install.sh`, `bootstrap/install.ps1` (adapted: names, paths, the command they run) | the same repository, `player-install/install.sh`, `install.ps1` | the same | MIT, as above | The one-line bootstrap: check the installer jar's sha256, run it on a Java the computer already has. |
| `tools/release-bundle.py` (adapted from `player-install.py`'s `bundle()`) | the same repository, `tools/player-install.py` | the same | MIT, as above | The stamped bootstraps and deterministic release files. |
| `tools/secret_patterns.py` (unchanged but for its header) | [ModdyTheWishWatch](https://github.com/jivinstev/ModdyTheWishWatch) `tools/secret_patterns.py` | `ed73fcdae7780aaf4745950495fff7ee6eb89103` | MPL-2.0 (`tools/MPL-2.0.LICENSE.txt`, Moddy LLC) | The one library of what a credential looks like: provider token shapes, `*_KEY=` assignments, Bearer, JWT, base64 that decodes to a key, and the live secret values of the environment, never printed. |
| `tools/secret-scan.py` (unchanged but for its header) | [ModdyTheWishWatch](https://github.com/jivinstev/ModdyTheWishWatch) `tools/secret-scan.py` | `ed73fcdae7780aaf4745950495fff7ee6eb89103` | MPL-2.0, as above | The secret scan: the tree, the index (pre-commit), commits (pre-push) and the whole history (CI). |
| `tools/leak-scan.py` (adapted: every tracked file is public; a `--staged` mode; the forbidden list from `FORBIDDEN_NAMES_FILE`; a version-context exception to the IPv4 rule; this repository's path rules) | [ModdyTheWishWatch](https://github.com/jivinstev/ModdyTheWishWatch) `tools/leak-scan.py` | `ed73fcdae7780aaf4745950495fff7ee6eb89103` | MPL-2.0, as above | Nothing private lands here: emails, routable IPs, bucket URLs, keys, and an optional forbidden-names list kept outside the repository. |
| `tools/licence-scan.py`, `tools/licence-rules.json` (adapted: the register's row format; this repository's allow-list and exemptions) | [ModdyTheWishWatch](https://github.com/jivinstev/ModdyTheWishWatch) `tools/licence-scan.py`, `tools/licence-rules.json` | `ed73fcdae7780aaf4745950495fff7ee6eb89103` | MPL-2.0, as above | No third-party code or text under a licence off the allow-list; every foreign copyright has a row here. |
| `tools/git-hooks/pre-commit`, `tools/git-hooks/pre-push` (adapted: which scans run) | [ModdyTheWishWatch](https://github.com/jivinstev/ModdyTheWishWatch) `tools/public-hooks/pre-commit`, `pre-push` | `ed73fcdae7780aaf4745950495fff7ee6eb89103` | MPL-2.0, as above | Run the scans at commit and push (`tools/install-hooks.sh`). |
| `tools/MPL-2.0.LICENSE.txt` | [ModdyTheWishWatch](https://github.com/jivinstev/ModdyTheWishWatch) `LICENSE` | `ed73fcdae7780aaf4745950495fff7ee6eb89103` | MPL-2.0 | The licence text that travels with the files above. |

Not kept here, downloaded at install time from their official channels, pinned by version and hash in `bundles/`:
Essential and Simple Voice Chat (Modrinth), Moddy and Moddy Worlds (their GitHub releases), NeoForge
(maven.neoforged.net), Minecraft and its Java runtime (Mojang).
