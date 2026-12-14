# Working on moddy-friends

Experimental. Read `README.md` and `docs/DECISIONS.md` first; a decision marked OPEN is the owner's, not yours.

## Rules
- **Write as if this repository is public.** It starts private and is meant to become public, because players
  download its installer anonymously from its releases. Never reference a private repository, private servers,
  people, costs or operations. Never commit a secret, an API key, or anything a player typed; refer to a key only by
  its environment variable.
- **Never bundle or copy another project's files** unless its licence is on this allow-list: MIT, BSD-2/3-Clause,
  Apache-2.0, MPL-2.0, ISC, Zlib, Unlicense, CC0. Essential (all rights reserved), Simple Voice Chat (all rights
  reserved), AutoModpack (LGPL-3.0) and Prism Launcher (GPL-3.0) are DOWNLOADED at install time from their official <!-- licence-scan: allow names the licences of projects we download, never copy -->
  channels, pinned by version and hash, never copied in. Code reused from mc-mod-version-upgrade (MIT) keeps its
  copyright notice and gets a row in `THIRD_PARTY.md`.
- **Never handle Microsoft or Minecraft account tokens**, never launch the game in offline mode for a player, never
  modify a launcher's database, never run a resident process.
- **Never delete or overwrite what we did not install**: a player's worlds, settings, or other mods. The installer
  records what it owns and repair touches only that.
- **Treat an invitation as untrusted input**: it carries no URL, path or command; every field is validated against
  an enum, a bound or a pattern.
- **Portable Python** for the tools and tests (the installer itself is the jar, F22): Python 3.9, standard library
  only, runs on macOS, Windows and Linux (the same rules as mc-mod-version-upgrade's CLAUDE.md "Portability" section:
  `encoding="utf-8"` on every text open, paths compared as resolved `Path`s, no GNU-only tools, sorted directory
  listings).
- **Run `./tools/install-hooks.sh` once per clone.** It points git at `tools/git-hooks/`: before every commit and
  push they run the secret scan (`tools/secret-scan.py`: token shapes, and the live values of your environment's
  API keys, never printed), the leak scan (`tools/leak-scan.py`: emails, routable IPs, keys, forbidden names), the
  licence scan (`tools/licence-scan.py`, rules in `tools/licence-rules.json`) and `tools/bundle-check.py` (no jar,
  zip, archive or executable binary). CI runs them all over the tree, and the secret and bundle checks over the
  whole history. **Never bypass a refusal with `--no-verify`.** A line that only names a licence carries
  `licence-scan: allow <reason>`; a documented fake token goes on a line marked `secret-scan: allow`, and a test's fake
  token is built by concatenation.
- **The forbidden-names list lives OUTSIDE this repository** (`FORBIDDEN_NAMES_FILE`, `--forbidden PATH`, or
  `./tools/install-hooks.sh --forbidden PATH`) and is never committed: the list itself would leak. Without one the scans
  use their built-in rules only, as CI does. Names can also come from the environment, `$MODDY_FORBIDDEN_NAMES`
  (comma separated): the leak scan adds them, and the pre-commit and commit-msg hooks refuse a staged line or a
  message that carries one.
- **If a real secret ever lands in a commit, rotate it first**, then tell the maintainer; a later commit that deletes
  it does not take it out of the history.
- Workers on this repository run Opus 5.5 at medium effort (decided 2026-12-02).

## Which test a change needs (F26, maintainer 2026-12-05)
- **A bundle that only moves Moddy, Moddy Worlds, NeoForge or Just Moddy pins** (no Moddy Friends code, no Moddy
  Friends or multiplayer-mod pin, no new version) is checked by the **pin check** alone: `tools/pin-check.py`, run by
  `.github/workflows/pin-check.yml` on the pull request that adds the bundle. Minutes on GitHub's runners, no account.
  **Never run the end-to-end test or tier 2 for it.** Pin one with `tools/pin-bundle.py`, holding the multiplayer mods
  where the newest bundle has them (`--hold`); `pin-check.py plan` says which kind a bundle is.
- **A new Moddy Friends release or ladder, a multiplayer mod pin (e4all, Simple Voice Chat, AutoModpack), a new
  version, or a change to the join path** is checked by the **end-to-end test, tier 1** (`.github/workflows/e2e.yml`,
  GitHub, no account). The pin check refuses such a bundle and says so.
- **Tier 2** (real accounts, outside this repository) is for what tier 1's stand-ins cannot show, at a Moddy Friends
  release; never for a pin bump.
- **Moddy's and Moddy Worlds' full releases are followed by `.github/workflows/follow.yml` (F27)**, hourly: it runs the
  pin check itself and publishes (uploads the bundle to the `bundles` release, makes it `current.json`; it commits
  nothing, so `bundles/` can lag the release) only when it is green; a red opens the `follow-red` issue. Never publish or delete a `bundle-<id>.json` on the `bundles` release by hand.

## The installer (`java/`)
- **Java 21 bytecode** (`--release 21`), so one jar runs on Java 21 (Minecraft 1.21.x) and Java 25 (26.x). **JDK only,
  Swing/AWT for the window: no runtime dependency**, and no test library either (`java/test/.../TestMain.java` runs
  the tests). Build with `java java/Build.java` from the root: no Gradle wrapper (this repository keeps no jar).
- **It is the only installer** (F22, owner 2026-12-05): the window and the commands, and the paste line runs nothing
  else. Do not add an installer in another language. It keeps reading, repairing and uninstalling what the removed
  Python installer wrote (`tests/fixtures/state/`, `MiscTest`), and it reads the bundles `tools/pin-bundle.py` writes
  (`moddy_friends/bundle.py` is the schema's other reader: a schema change lands in both, with tests in both).
- The window (`java/src/moddyfriends/ui/`) only asks and shows: every decision is the core's (`Core`, `Invite`,
  `Bundle`), so the window and the commands cannot disagree. It follows the owner's approved design (ten screens,
  760x540); `ShotsTest` paints every screen to `java/build/shots/` (a CI artifact): look at them after a UI change.
  Every button keeps a mnemonic and every screen's primary button is the default (Enter). A focus ring is drawn only for keyboard focus
  and inside the component (`Ui.focusShown`); mnemonic letters are underlined while Alt is held (`Ui.mnemonicsShown`).
  CI's `desktop` job opens the packaged window on real Windows, macOS and Linux desktops and drives it with
  `java/drive/` (a Java agent, never in the installer); look at its `desktop-shots-<os>` artifacts after a UI change.
- Releases: `.github/workflows/release.yml` from a tag `v<X.Y.Z>` on `main`, always a pre-release, then the release check
  (`.github/workflows/release-check.yml`, F28) on the published pre-release's own files: the window both ways on three
  desktops, a real headless install on three systems, the friends end-to-end smoke. **All green promotes it
  automatically** (a full release and the latest, signed off by the check's run); a red check promotes nothing and opens
  the `release-red` issue. `hold = true` releases without the automatic promotion; the owner can still promote by hand
  (`promote`, `played_by`). Never promote from a branch run (the check refuses). The downloads are unsigned (F11).
- The launch scripts (`launchers/`) never download a Java; their search order is the issue's, and `LauncherTest`
  holds them to it on each OS. Keep `*.cmd` CRLF (`.gitattributes`).
- Every network read goes through `Net`; `HttpNet` reaches only its listed hosts. A new host is a deliberate edit there,
  with its reason.

