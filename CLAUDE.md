# Working on moddy-friends

Experimental. Read `README.md` and `docs/DECISIONS.md` first; a decision marked OPEN is the owner's, not yours.

## Rules
- **Write as if this repository is public.** It starts private and is meant to become public, because players
  download its installer anonymously from its releases. Never reference a private repository, private servers,
  people, costs or operations. Never commit a secret, an API key, or anything a player typed; refer to a key only by
  its environment variable.
- **Never bundle or copy another project's files** unless its licence is on this allow-list: MIT, BSD-2/3-Clause,
  Apache-2.0, MPL-2.0, ISC, Zlib, Unlicense, CC0. Essential (all rights reserved), Simple Voice Chat (all rights
  reserved), AutoModpack (LGPL-3.0) and Prism Launcher (GPL-3.0) are DOWNLOADED at install time from their official
  channels, pinned by version and hash, never copied in. Code reused from mc-mod-version-upgrade (MIT) keeps its
  copyright notice and gets a row in `THIRD_PARTY.md`.
- **Never handle Microsoft or Minecraft account tokens**, never launch the game in offline mode for a player, never
  modify a launcher's database, never run a resident process.
- **Never delete or overwrite what we did not install**: a player's worlds, settings, or other mods. The installer
  records what it owns and repair touches only that.
- **Treat an invitation as untrusted input**: it carries no URL, path or command; every field is validated against
  an enum, a bound or a pattern.
- **Portable Python**: Python 3.9, standard library only, runs on macOS, Windows and Linux (the same rules as
  mc-mod-version-upgrade's CLAUDE.md "Portability" section: `encoding="utf-8"` on every text open, paths compared as
  resolved `Path`s, no GNU-only tools, sorted directory listings).
- Workers on this repository run Opus 5.5 at medium effort (decided 2026-12-02).
