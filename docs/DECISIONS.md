# Decisions

Each row: the question, the current recommendation, and its state (OPEN = waiting for the owner).

| # | Question | Recommendation | State |
|---|---|---|---|
| F1 | Who is it for? | Anyone. For a young child, the parent decides and runs the installer. No age gate; the pages link to each third-party mod's terms and privacy policy, and the setup guide says how a parent allows multiplayer for a child Microsoft account. | TAKEN (decided 2026-12-02) |
| F2 | Transport | Essential (friends, invites and relayed voice in one mod); e4mc only as the fallback if Essential fails the spike. | TAKEN (decided 2026-12-02) |
| F3 | Mod sync in V1 | The invitation pins the shared set (a bundle id plus the host's Moddy version) and the guest installer installs exactly that. AutoModpack is added once the spike proves it works through Essential's relay, labelled beta. | TAKEN (decided 2026-12-02) |
| F4 | Guest launcher | The official Minecraft Launcher: a new isolated profile per host, as mc-mod-version-upgrade's player installer already makes. | TAKEN (decided 2026-12-02) |
| F5 | Moddy's resource pack is pushed to guests from 127.0.0.1 and is required | Fix in Moddy itself: a guest that has the mod is not pushed the pack; a world opened to LAN advertises a reachable address. | TAKEN (decided 2026-12-02), in progress |
| F6 | Moddy by default | On by default for the host; guests follow the host's exact version; Moddy Worlds opt-in. Moddy is installed from its **GitHub releases** (Modrinth approval may take months): the newest full release for the Minecraft version, so a current release is promoted on GitHub after this week's version round succeeds. | TAKEN (decided 2026-12-02) |
| F7 | Where the code lives | This repository: bundle pins, invitation format, host/join/repair. mc-mod-version-upgrade: only generic improvements, if any (it names no mod). Moddy: the F5 fix. The website: the landing pages. | TAKEN (2026-12-02: a separate repository) |
| F8 | Licence of this repository | MIT, matching mc-mod-version-upgrade whose installer code it reuses. | TAKEN (decided 2026-12-02) |
| F9 | Minecraft versions | **Every version where the multiplayer mods all have NeoForge builds**, resolved from Modrinth, not a fixed list. On 2026-12-02: 1.21.1, 1.21.8, 1.21.11, 26.1.2, 26.2, 26.3 (1.21.10, 26.1 and 26.1.1 have no Essential build). Moddy is offered where it has a release for that version; on a version without one (1.21.1) the installer says plainly that Moddy is not available there and friend play still works. | TAKEN (decided 2026-12-02) |
| F11 | Code signing | Deferred: unsigned releases, with the SmartScreen/Gatekeeper workaround in the release notes and on the site; revisit before a wide launch (options: Azure Trusted Signing for Windows, an Apple Developer account plus notarization for macOS) | TAKEN (2026-12-03) |

## Invitation format (v1)

`https://www.moddythewishwatch.com/friends/join#i=<code>`, where `<code>` is the unpadded base64url encoding of a UTF-8
JSON object, at most 1024 characters. The installer takes the same code: `join <code>`.

```json
{"v": 1,
 "host": {"name": "ExamplePlayer", "uuid": "0123456789abcdef0123456789abcdef"},
 "mc": "1.21.8",
 "neo": "21.8.57",
 "bundle": "2026-12-02.1",
 "moddy": "1.0.17",
 "worlds": ["isle"]}
```

| field | rule |
|---|---|
| `v` | exactly `1`; anything else is refused with "this invitation needs a newer installer" |
| `host.name` | `^[A-Za-z0-9_]{3,16}$` (a Java Edition name) |
| `host.uuid` | `^[0-9a-f]{32}$` |
| `mc` | one of the Minecraft versions the bundle `bundle` lists |
| `neo` | `^[0-9]+(\.[0-9]+){2,3}(-beta)?$` (three numbers, or four as NeoForge for Minecraft 26.x has: `26.3.0.117`), and the bundle must list it for `mc` |
| `bundle` | `^[0-9]{4}-[0-9]{2}-[0-9]{2}\.[0-9]+$`; a bundle published in this repository's releases |
| `moddy` | `null` or `^[0-9]+\.[0-9]+\.[0-9]+$`; a Moddy release that exists for `mc` |
| `worlds` | a subset of `["isle", "arena"]`; empty unless `moddy` is set |

Unknown fields are ignored. Nothing in an invitation is a URL, a path or a command: every download comes from a
provider the bundle names (Modrinth's CDN, or a GitHub release asset of a repository the bundle names), checked
against the hash the bundle pins. An invitation is setup metadata, not permission to join: the host still invites the
friend in Essential.

## Implementation notes

Details the installer had to fix that the decisions above leave open; each can be changed.

- **F9, which builds count.** A mod's NeoForge build for a Minecraft version counts when it is a `release`, else a
  `beta` (the bundle records the channel). For **Essential only**, the build must also be from Essential's newest
  version (`current_only` in `tools/pin-bundle.py`): Essential is a live network service, and 1.21.3, 1.21.5 and 1.21.7
  have only Essential 1.4.1.1 (the newest is 1.5.2). With that rule the 2026-12-02 pin run gives 1.21.1, **1.21.4**,
  1.21.8, 1.21.11, 26.1.2, 26.2 and 26.3: 1.21.4 has both Essential 1.5.2 and Simple Voice Chat, so it is in, unlike the
  list in F9.
- **F6, which Moddy.** The host gets the bundle's newest full Moddy release for the version. A Moddy jar already in the
  host's instance is kept when it is byte for byte a release the bundle pins (its newest full release or its newest
  pre-release), and the invitation names that version; guests install exactly it.
- **Release flags without GitHub's API.** The pin tool reads Moddy's and Moddy Worlds' releases through GitHub's API
  when it answers, else from git tags, the release page and the jar itself (hashed by the pin tool,
  `sha256_source: computed`). When the full/pre-release flag cannot be read, it is recorded as `unknown`, never
  guessed. The installer never installs an `unknown` Moddy by default (F6 says full release); for a Moddy World, which
  the host asks for by name, it uses the `unknown` pin when no full release is known, and says so.
- **`neo` (corrected 2026-12-02).** The rule first written here took three numbers only, which cannot name NeoForge
  for Minecraft 26.x; that was a mistake in the spec, corrected in place (still `v: 1`). The bundle pins one NeoForge per Minecraft version (Moddy's own pin at its release's tag, else the newest
  NeoForge of the line) and the invitation carries that one. A host whose instance runs another NeoForge of the same
  line is told which version the friends get.
- **#2, the Java installer (2026-12-03).** Option (a), a rewrite in Java, as the owner approved. Two choices made while
  building it:
  - *Build tool:* `java java/Build.java`, a single-file Java program that compiles, tests and jars with the JDK's own
    compiler. Gradle needs its wrapper jar committed, which this repository refuses (`tools/bundle-check.py`), or a
    Gradle on every machine and CI runner; a JDK is all the single file needs. The tests use a twenty-line runner
    rather than JUnit for the same reason: nothing to download.
  - *The Modrinth App's `app.db`:* read with a minimal read-only SQLite reader written from the published file format
    (`java/src/moddyfriends/Sqlite.java`, about 350 lines: the header, b-tree pages, overflow chains, records, the
    write-ahead log). Skipping it would leave every profile made by a current Modrinth App (which no longer writes
    `profile.json`) out of the picker, with only "choose its folder" as the way in; the Python tool reads it, so the
    Java tool does too. It is tested against databases Python's `sqlite3` writes.
