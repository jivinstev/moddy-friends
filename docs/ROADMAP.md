# Roadmap

Where Play with Friends stands, and what is left. Decisions are in `docs/DECISIONS.md`. Updated 2026-12-03.

## Done
- The installer: `host`, `join`, `repair`, `uninstall`, invitation v1, and pinned versions for Minecraft 1.21.1, 1.21.4, 1.21.8, 1.21.11, 26.1.2, 26.2 and 26.3. CI is green on Linux, macOS and Windows (#1).
- Secret, leak, licence and no-binaries scans run at commit, at push and in CI.
- VM end-to-end tests (`tests/e2e/install/`):
  - every pinned version installed by `join` and booted to the title screen;
  - `host`, `repair` and `uninstall` on CurseForge, Prism and Modrinth App instance layouts;
  - website → command → profile;
  - the `install.sh` bootstrap on a machine with no Python;
  - the official launcher keeping the "Play with" profiles.
- Moddy itself: a friend who has Moddy is no longer pushed the resource pack, and a world opened to LAN serves it at a reachable address.

## In progress
- Follow-ups:
  - each unsupported version shown with its reason;
  - the instance picker marks unsupported instances;
  - `host --dry-run` shows the link;
  - `uninstall` restores the jars it replaced;
  - matching wording.
- Two-client LAN tests (`tests/e2e/lan/`):
  - Moddy's pack before and after the fix;
  - voice chat both ways, by tone detection;
  - AutoModpack's sync, and the network connections it uses;
  - a read of Essential's source on whether its tunnel would carry those connections.
- The website: show only the visitor's OS command; a terse version line, with "Why not my version?".

## In progress: the Java installer (#2)
- PR A: the core in Java (`java/`), at parity with `friends.py`: the same commands, rules and state file, tested
  against the Python tool on Linux, macOS and Windows, and run for real on Linux (`host` into a CurseForge layout,
  `join` into a fresh `.minecraft` with NeoForge's own installer, `repair`, `uninstall`).
- PR B: the window (Swing, the ten screens of the approved design, plus a "setting up" screen for a friend's join),
  the launch scripts that find an installed Java, and screenshots for the owner to grade.
- Left for #2: the jar and the launch scripts in a release (and the website's download buttons per OS); code signing
  (SmartScreen, Gatekeeper) is a decision for the owner; a macOS `.app` wrapper if the `.command` is not enough.

## Next
1. A Moddy release with the pack fix, promoted on GitHub. Until a full release newer than 1.0.9 exists:
   - hosts get Moddy 1.0.9;
   - Moddy Worlds on 1.21.8 is refused, because the pinned Worlds need Moddy 1.0.12 or newer.
2. Re-pin the bundle after that promotion.
3. The two-machine test through Essential: hosting, invites and voice across two networks; AutoModpack if #3 goes ahead. It needs two signed-in Microsoft accounts, so it cannot run in a VM.
4. The first release of this repository (`tools/release-bundle.py`). Then the website pages go live.
5. #2: the windowed Java installer (in progress, above); then code signing for Windows and macOS (a decision).
6. #3: AutoModpack, to keep any modpack in sync, decided on the LAN and source-reading evidence.

## Known limits
- Instances managed by CurseForge or the Modrinth App can lose the added mods when the launcher updates the pack. Running `host` again (or `repair`) puts them back.
- The official launcher shows profiles only after sign-in, so the installer's profile cannot be checked before a player signs in.
