# Moddy Friends (the mod)

A small NeoForge mod (mod id `moddyfriends`, MIT) for Minecraft 1.21.8, installed next to e4all, Simple Voice Chat and
AutoModpack. The plan and its rules are `docs/FRIENDS_MOD_PLAN.md`; the decisions F13 to F17 in `docs/DECISIONS.md`.

What it does, on the host's own game:

- **Only friends get in.** The friends list is the shared file in the plan (`friends.json`, schema 1). A guest is
  refused unless they are a real Minecraft account (a version 4 uuid) on the list; an unreadable list refuses every
  guest and tells the host. A real account that is refused shows the host a clickable "[Add as friend]".
- **Online Mode stays on.** Before e4all reads `config/e4all/e4all.toml`, the mod sets `offlineMode = false` and
  `welcomeShown = true` there, and keeps Dialtone and voice on (`dialtonePlayerEnabled`, `dialtoneHostEnabled`,
  `voiceP2PEnabled`; only those lines). When a world opens and on each guest's login, e4all's running
  value is checked (by reflection) and set back on. `/e4all offlinemode` (and `/e4mc`, and inside `/execute`) is
  refused for everyone, and e4all's Online Mode buttons are hidden.
- **Guests get no commands**: opening to LAN never turns on "Allow Commands" for everyone (the button is shown off
  and locked); the host keeps what their own world allows.
- **AutoModpack follows the session.** Each time e4all is given a domain, AutoModpack's `server.conf`
  `advertised-endpoint-host`/`-port` are set to it, then its own `/automodpack config reload` and
  `/automodpack host restart` run; guests are asked to wait a few seconds until that is done. The host then gets the
  invite to copy, `domain#amp1=<fingerprint>` (AutoModpack's pinned address, so a friend sees no certificate screen),
  in chat and as "Copy invite" on the pause and Friends screens. Any failure is told to the host in plain words.
- **Moddy Friends stays out of the pack and in `mods/`.** At each start the mod adds `mods/moddyfriends*.jar` to the
  host's AutoModpack `exclude` lists (every friend has the jar already, and AutoModpack warns about a jar it cannot find
  on Modrinth or CurseForge), and `moddyfriends` to `pinned-mod-ids` in `automodpack/client.conf`, so AutoModpack's
  first install of a pack does not move the jar out of `mods/`. AutoModpack reads that file before any mod runs, so the
  installers write it before the first launch; the mod keeps it.
- **An invite lets a friend straight into the host's next session.** On the friend's game, joining
  `domain#amp1=<fingerprint>` adds the new address to the approved addresses of each stored AutoModpack pack pinned to
  that same certificate, before AutoModpack's own check, so it shows no "New server address" screen
  (`core/AmpApproval`, `client/AmpInvite`). Anything else, or any doubt, changes nothing.
- **The Friends screen** (pause menu and title screen): each friend's face and name, Remove, and Add by name through
  Minecraft's own profile lookup.

It changes no code inside e4all or AutoModpack (only the settings and state files named above), and contacts no host the game does not already use.

## Build

No Gradle wrapper jar is kept in this repository. Install the Gradle version in `gradle-version.txt` and run, from the
repository root:

```
gradle -p mod build        # compile, the pure rules' tests (pureTest), the jar in mod/build/libs/
```

The pure rules (`src/main/java/moddyfriends/mod/core/`) import nothing from Minecraft; their tests
(`src/test/java/.../TestMain.java`) use no test library.
