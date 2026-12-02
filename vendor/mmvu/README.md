# Vendored from mc-mod-version-upgrade

These files are copied unchanged from [mc-mod-version-upgrade](https://github.com/jivinstev/mc-mod-version-upgrade)
(MIT, `LICENSE` in this folder), at the commit named in `THIRD_PARTY.md` at the repository root:

- `player-install.py`: GitHub release resolution, sha256 checks, placing jars (`place`), NeoForge + vanilla + Java
  (`ensure_game`), adding a launcher profile (`add_profile`).
- `real-install.py`: downloads, Mojang's files and Java runtime, `launcher_profiles.json` edits (atomic, with a backup).
- `install-port.py`: jar readers (mod ids, NeoForge floor) and NeoForge's headless client installer.
- `find-minecraft.py`: where the official launcher and Prism, MultiMC, the Modrinth App and CurseForge keep instances.

Do not edit them here: a fix belongs upstream first, then a fresh copy (and its commit in `THIRD_PARTY.md`).
`moddy_friends/mmvu.py` loads them.
