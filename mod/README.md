# Moddy Friends (the mod)

A small NeoForge mod (mod id `moddyfriends`, MIT), installed next to e4all, Simple Voice Chat and AutoModpack. `main`
builds it for Minecraft 1.21.1, the base of its version ladder (#10): each newer version is a `neoforge-<mc>` branch
made from the one below by mc-mod-version-upgrade. The pins are `gradle.properties`.
The plan and its rules are `docs/FRIENDS_MOD_PLAN.md`; the decisions F13 to F19 in `docs/DECISIONS.md`.

What it does, on the host's own game:

- **Only friends get in.** The friends list is the shared file in the plan (`friends.json`, schema 1). A guest is
  refused unless they are a real Minecraft account (a version 4 uuid) on the list; an unreadable list refuses every
  guest and tells the host. A real account not on the list reads one generic line, "You can't join this game." (it
  names nobody, F18), and the host privately gets a clickable "[Add as friend]".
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
- **Moddy Friends, Moddy and the Moddy Worlds stay out of the pack and in `mods/`** (F29). At each start the mod adds
  `mods/moddyfriends*.jar`, `mods/moddingfromamod-*.jar` and `mods/<id>-*.jar` for each Moddy World to the host's
  AutoModpack `exclude` lists (every friend has their own from the installer, and AutoModpack warns about a jar it
  cannot find on Modrinth or CurseForge), and the same ids to `pinned-mod-ids` in `automodpack/client.conf`, so
  AutoModpack's first install of a pack does not move them out of `mods/` and a pinned jar there is the one loaded. The
  mod cannot read the installer's bundle, so it reads the Worlds off the mods loaded: every mod whose id starts with
  `moddy` and that depends on `moddingfromamod` (the installer names each World's jar `moddy<world>-…`); a mod that
  merely builds on Moddy under another id still goes through the pack. AutoModpack reads client.conf before any mod
  runs, so the installer writes it before the first launch; the mod keeps it.
- **An invite lets a friend straight into the host's next session.** On the friend's game, joining
  `domain#amp1=<fingerprint>` adds the new address to the approved addresses of each stored AutoModpack pack pinned to
  that same certificate, before AutoModpack's own check, so it shows no "New server address" screen
  (`core/AmpApproval`, `client/AmpInvite`). Anything else, or any doubt, changes nothing.
- **The Friends screen** (pause menu and title screen): each friend's face and name, Remove, and Add by name through
  Minecraft's own profile lookup; "Let my friends see when I'm playing" (on by default); which friends are playing
  now, and for any other friend the one answer "<name> isn't hosting a game you can join right now."
- **The friends lobby** (`docs/LOBBY_PROTOCOL.md`, F18; `core/Lobby`, `core/Advertiser`, `client/LobbyClient`,
  `client/FriendsPlaying`). The game signs in with Mojang's own server-join check (the access token goes only to
  Mojang, through the game's session service). While a world is open to friends through e4all and AutoModpack points
  at it, the host's game advertises the address to the uuids on its friends list, renews it each minute, re-advertises
  when the list changes and withdraws when the world closes or the game quits. A friend's Multiplayer screen shows
  "Friends playing" at the top (face, name, version, Join), polled every 30 s while it is open, and only for hosts on
  the friend's own list (rule M); a game on another version is greyed, "Playing on <v>". Join approves the new address
  in AutoModpack exactly as an invite does, then connects. The setting lives in `lobby.json` beside `friends.json`
  (`{"schema": 1, "listed": true}`; no file means on, a damaged one off). The lobby is
  `https://friends.moddythewishwatch.com`; the JVM property `moddyfriends.lobbyUrl` overrides it for tests only
  (https, or plain http to localhost or 127.0.0.1). Every call runs on one background thread; a failure only shows
  "Can't reach the lobby right now." in the friends area, and no lobby log line names a player, an address, a uuid or
  a token. The invite link still works as before.

It changes no code inside e4all or AutoModpack (only the settings and state files named above), and contacts no host
the game does not already use but the lobby.

## Build

No Gradle wrapper jar is kept in this repository. Install the Gradle version in `gradle-version.txt` and run, from the
repository root:

```
gradle -p mod build        # compile, the pure rules' tests (pureTest), the jar in mod/build/libs/
```

The pure rules (`src/main/java/moddyfriends/mod/core/`) import nothing from Minecraft; their tests
(`src/test/java/.../TestMain.java`) use no test library.

- **Lobby changes never break a released copy** (`docs/LOBBY_PROTOCOL.md` "Old copies keep working"): CI's `lobby-compat` job replays every released jar's lobby code against the current lobby on every pull request.