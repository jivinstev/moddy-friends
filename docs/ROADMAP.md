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

## Also done
- Follow-ups (#4): each unsupported version listed with its reason and unselectable, the dry-run invitation link, `uninstall` restoring what it replaced, matching wording.
- Two-client LAN tests (`tests/e2e/lan/`): Moddy's pack before and after the fix; voice chat both ways by tone detection; AutoModpack's sync on LAN and the connections it opens; and a reading of Essential's source, which predicts AutoModpack fails through Essential (#3).
- The website pages: only the visitor's own command, the versions as two short lists, "Why not my version?" (live behind "Coming soon").

## Keep your mods (#3: F12 done, the issue stays open)
- F12: friends get the host's other mods through Modrinth, without AutoModpack (which cannot work through Essential's
  relay). `host` looks the instance's other mods up by hash and puts their Modrinth version ids in a v2 invitation;
  `join` installs them from cdn.modrinth.com, checked by hash. Both installers, at parity, and the window's Host 4 and
  Join 2 screens.
- Limits: a mod only on CurseForge (or homemade) cannot be shared: `host` names it and the friends add it by hand.
  A change to the host's mods needs a new link and a new `join`; there is no live sync.
- Left: the website's join page accepting v2 codes (up to 8192 characters) and showing the mods count.

## The Java installer (#2)
- F22 (2026-12-05): the jar is the only installer; the Python installer (`friends.py`) and the paste line's
  portable-Python fallback are removed.
- PR A: the core in Java (`java/`), at parity with `friends.py`: the same commands, rules and state file, tested
  against the Python tool on Linux, macOS and Windows, and run for real on Linux (`host` into a CurseForge layout,
  `join` into a fresh `.minecraft` with NeoForge's own installer, `repair`, `uninstall`).
- PR B: the window (Swing, the ten screens of the approved design, plus a "setting up" screen for a friend's join),
  the launch scripts that find an installed Java, and screenshots for the owner to grade.
- Release packaging: `.github/workflows/release.yml` builds, tests and publishes a pre-release from a tag `v<X.Y.Z>`:
  the jar, a download per system with its launch script (`Moddy-Friends-Windows.zip`, `Moddy-Friends-macOS.zip`,
  `Moddy-Friends-Linux.tar.gz`, executable bits kept, byte-identical for the same inputs), the paste line's scripts,
  the bundles and `SHA256SUMS`; the notes say how to get past the unsigned warnings.
- The window on real desktops in CI (the `desktop` job): Windows, macOS and Linux, started by the packaged launch
  script and driven with `java.awt.Robot` through Start, Host 1, Join 1 and Join 2, with photographs.
- Polish: no outline around the chosen row (a focus ring only for keyboard focus, drawn inside the component), and the
  mnemonic letters underlined while Alt is held.
- Left for #2:
  - the website's download buttons for each OS;
  - code signing for SmartScreen and Gatekeeper: deferred (F11), with the paste line (#14) as the main install; a macOS `.app` wrapper if the `.command` is not enough;
  - the two-machine test on real players' computers (a real Minecraft Launcher, Prism, Modrinth App, CurseForge).

## Next
1. A Moddy release with the pack fix, promoted on GitHub. Until a full release newer than 1.0.9 exists:
   - hosts get Moddy 1.0.9;
   - Moddy Worlds on 1.21.8 is refused, because the pinned Worlds need Moddy 1.0.12 or newer.
2. Re-pin the bundle after that promotion.
3. The two-machine test through Essential: hosting, invites and voice across two networks, and a v2 link with the host's other mods. It needs two signed-in Microsoft accounts, so it cannot run in a VM.
4. Promote the first pre-release (`v0.1.0`, built by `.github/workflows/release.yml`) to a full release at launch, so
   `releases/latest/download/...` reaches it. Then the website pages go live, with a download button per OS.
5. #2: what is left above; code signing is deferred (F11), revisited before a wide launch.
6. #3 stays open for what F12 cannot share (mods not on Modrinth): AutoModpack, or a companion mod.

## Known limits
- Instances managed by CurseForge or the Modrinth App can lose the added mods when the launcher updates the pack. Running `host` again (or `repair`) puts them back.
- The official launcher shows profiles only after sign-in, so the installer's profile cannot be checked before a player signs in.
