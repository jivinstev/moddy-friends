# Plan: play with friends over e4all, with a friends list

Status: building (2026-12-04). Decisions: F13, F14, F15–F17 in `DECISIONS.md`.

## What changes

The transport is **e4all** (MIT; a fork of e4mc): the host opens a world to LAN and e4all gives it a public address
through a relay; friends join with that address. It carries Simple Voice Chat. Measured on two real accounts
(2026-12-03): joins, voice both ways (also with the friend's UDP blocked), no age, terms or account screens.

What e4all does not do, and this repository adds:

1. **Only friends get in.** The host keeps a friends list. The host's game admits a player only if they have a real
   Minecraft account (not a made-up name) and are on the list.
2. **Online Mode stays on** (F14). e4all has no lock, and a guest with commands can turn it off. Our mod turns it
   back on, hides the button and refuses the command, and the join rule above refuses made-up accounts in any case.
3. **Guests get no commands.** "Allow Commands" is forced off for guests.
4. **No Discord link** in a child's chat (e4all's first-hosting message).
5. **AutoModpack works every session** (F17): it syncs the host's mods and settings to friends. Its server must be told
   each session's new address, or a friend's rejoin after the sync fails; the mod does that, and gives the host a copyable
   `address#amp1=<fingerprint>` that skips AutoModpack's certificate screen.

These live in a small NeoForge mod of our own, **Moddy Friends** (`mod/`, mod id `moddyfriends`, MIT), installed by
the installer next to e4all, Simple Voice Chat and AutoModpack.

## The friends list

One file per computer user, shared by the installer and the mod (every Minecraft version and instance reads the same
list):

| OS | path |
|---|---|
| Windows | `%APPDATA%\moddy-friends\friends.json` |
| macOS | `~/Library/Application Support/moddy-friends/friends.json` |
| Linux | `$XDG_DATA_HOME/moddy-friends/friends.json` (default `~/.local/share/moddy-friends/friends.json`) |

```json
{"schema": 1,
 "friends": [{"uuid": "0123456789abcdef0123456789abcdef", "name": "ExamplePlayer", "added": "2026-12-04T10:00:00Z"}]}
```

- `uuid` (32 lowercase hex, no dashes) is who the friend is; `name` is for display and is refreshed from Mojang
  (names can change). At most 200 friends, no repeated uuid.
- A name is added only after Mojang confirms it is a Java account, and the uuid Mojang gives is stored: the installer
  asks `api.mojang.com` (it already does, for the host's own name) and shows the face from the skin
  (`sessionserver.mojang.com`, `textures.minecraft.net`); the mod asks through Minecraft's own profile lookup and draws
  the face with the game's own skin code. No new host.
- Writes are atomic (temporary file, then rename), and a writer re-reads the file first and merges by uuid, so the
  installer and a running game cannot lose each other's change.
- A file whose `schema` is not 1, or that does not parse, is never overwritten. The mod then **admits no guest** and
  tells the host why (fail closed).

## The join rule (host side)

Applied when a player logs in to the host's game (the vanilla whitelist point, `PlayerList.canPlayerLogin`), in this
order:

1. The host themself: always.
2. A player whose uuid is not a real account's (Minecraft makes a made-up name's uuid from the name: version 3; a real
   account's is version 4): refused.
3. The list cannot be read: refused, and the host is told.
4. A real account not on the host's list: refused. The host is told privately that the player tried, with
   [Add as friend].

Every refusal reads the same one line, "You can't join this game.", which names nobody and does not say why (F20,
owner 2026-12-04; the not-on-the-list line once named the host to a stranger, and the other two once said why). The
host's private chat line says why.

The game's log never names a player, an account id, an address or an invite (F20): a join is logged as its verdict
alone, and AutoModpack's approvals as counts.

If Online Mode is ever off, e4all makes every guest look like a made-up account, so rule 2 refuses everyone: it fails
closed, never open.

## Phases

| | What | Where | Proof |
|---|---|---|---|
| **P1** | The mod on 1.21.8: friends file, join rule, Online Mode lock (config, command, buttons), no guest commands, welcome message off, AutoModpack pointed at each session's address with a copyable invite, an in-game Friends screen (list with faces, add by name, remove) from the pause menu | `mod/` | unit tests for every pure rule; a two-client run on a disposable VM: a friend joins, a real account not on the list is refused, a made-up account is refused with Online Mode forced off, a guest's `/e4all offlinemode` refused; screenshots of every screen for the owner |
| **P2** | The installer: the Friends list in the window and the commands (`friends list/add/remove`); host and guest get e4all, Simple Voice Chat, AutoModpack and Moddy Friends instead of Essential (AutoModpack brings the rest); bundles and supported versions recomputed (F9) | `java/`, `moddy_friends/`, `friends.py`, `tools/pin-bundle.py` | both installers' tests and parity tests; screenshots of the new screen |
| **P3** | Sharing the session address (below) | mod, installer, the site | |
| **P4** | The mod on every other supported version (1.21.1 … 26.3) | `mod/` | a boot and join test per version |
| **P5** | Two real homes: two families' computers on different home internet | owner | |

## Open

- **The session address changes every time the host opens to LAN** (e4mc's server picks it; nobody can make it
  stick). P3's proposal: the mod's "Copy invite" puts the address into the same join link the site already reads, so a
  family sends one link per session through their own messenger, and the installer's `join` opens Minecraft straight
  into the game.
- **The relays are e4mc's author's**, run free with no promise; e4all says it uses them and she is on e4all's Modrinth
  team. Upstream asks (a lock setting in e4all; a way to turn off the Discord line) are drafted for the owner to read
  before anything is posted.

- **P1's run (2026-12-04, 1.21.8, one VM, two real accounts and a made-up one)**: every check passed except voice through
  e4all's relay (also failing without our mod, in the e4all spike). Three things for the owner, and what came of them:
  1. *A new address each session made AutoModpack ask the friend "New server address: Refuse / Allow".* **Built**: on the
     friend's game, a join with an invite (`domain#amp1=<fingerprint>`) adds the new address to the approved addresses
     of each stored pack whose certificate pin is that same fingerprint, before AutoModpack's login check
     (`core/AmpApproval`, the rule and its unit tests; `client/AmpInvite`, the file work, under AutoModpack's own lock
     files, written atomically). No fingerprint, or a pack pinned to anything else: nothing is touched. Any doubt (a
     lock held, a file that does not read, AutoModpack changed): nothing is touched, and AutoModpack's own screens stand.
  2. *AutoModpack's red "not found on Modrinth or CurseForge" warning was about `moddyfriends.jar`.* **Built**: the host's
     `server.conf` leaves `mods/moddyfriends*.jar` out of the pack (both installers, and the mod at each start, adding
     only that one exclusion). Found on the way: AutoModpack's first install moves out of `mods/` every jar its pack does
     not carry ("1 existing mod files will be removed"), unless that jar's mod id is in the client's
     `automodpack/client.conf` `pinned-mod-ids`. AutoModpack reads that file before any other mod runs, so both
     installers write `pinned-mod-ids: [moddyfriends]` before the first launch, adding only that id to a file that is
     there (the mod keeps it too, from the next start). Since F29 (2026-12-06) Moddy and the Moddy Worlds are left out and pinned the same way: each
     player keeps their own.
  3. *AutoModpack runs before the join rule*, so a non-friend can download the pack and restart before being refused.
     Unchanged.

- **P1's second run (2026-12-04, the same VM recipe)**: the friend's first sync showed no red warning and no removal;
  `mods/` kept one Moddy Friends (neither deleted nor doubled); a non-friend was refused and the host got "[Add as
  friend]"; a made-up account was refused; the host's next session (a new domain) let the friend straight in with the
  invite, no Refuse/Allow screen, and voice worked both ways after it (a tone each way, a silent control).
  **Voice and hard networks** (the friend allowed only some traffic):

  | Friend's network | Joins | Voice |
  |---|---|---|
  | open | yes, Dialtone direct | both ways |
  | UDP blocked, TCP 8443 open | yes | both ways, over e4all's relay on port 8443 |
  | only TCP 443, TCP 25565 and DNS | **no**: the game stays on "Connecting to the server..." | - |
  | the same, Dialtone off | yes, over the e4mc relay | **no** |

  The third row is e4all's own fault and happens without Moddy Friends: when its voice path (Dialtone) fails, e4all's
  fallback to the e4mc relay throws an error inside the connection and the join hangs. The mod keeps Dialtone and voice
  on (`dialtonePlayerEnabled`, `dialtoneHostEnabled`, `voiceP2PEnabled`), because without them there is no voice at all.
  **Owner's decision**: keep Dialtone on (voice everywhere but on the hardest networks, where the friend cannot join),
  or turn it off (everyone joins, nobody has voice). Two ways out, neither built: e4all fixing the fallback and offering
  its relay on port 443 (an upstream ask, below); or carrying voice inside the Minecraft connection itself. Simple Voice
  Chat lets an add-on supply its own socket (e4all does this for Dialtone), so a small add-on could send voice packets
  as the game's own custom payloads: about 300 to 600 lines on both sides, and voice then shares the game's TCP
  connection, adding the relay's round trip (about 150 to 200 ms measured) and stalling when a packet is lost. No
  existing add-on was found that does this for Simple Voice Chat under a licence we can use.

  **Measured, not shipped**: with e4all and Simple Voice Chat also left out of the pack, on a host with no other mods,
  the friend saw no AutoModpack screen and no restart, and joined and talked as before. It would make the friend depend
  on the installer's versions of those two mods matching the host's.

- **Upstream asks, drafted for the owner, not posted:**
  - *AutoModpack*: "An address that carries a pin (`host#amp1=<fingerprint>`) for a server whose stored pack is pinned to
    that same certificate could be approved for that pack without the 'New server address' screen: the certificate
    proves it is the same server. Hosts on tunnels such as e4mc get a new address every session." Until then, Moddy
    Friends does this on the friend's game.
  - *e4all*: "When Dialtone is on and the direct path and the relay on 8443 are both blocked, the fallback to the e4mc
    relay fails inside the connection and the join hangs on 'Connecting to the server...'. Could the fallback join
    without voice, and could the relay also be offered on port 443?"

## Versions (Modrinth, NeoForge, 2026-12-04)

| Minecraft | e4all | Simple Voice Chat | AutoModpack |
|---|---|---|---|
| 1.21.1, 1.21.4, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2 | 2.5.5 | 2.6.22 | 4.0.7 release; 5.0.0-rc.7 beta (tested) |
| 26.3 | 2.5.5 | 2.6.27 beta | 5.0.0-rc.7 beta only |

One e4all jar covers 1.20.5 to 26.4. Without Essential, 1.21.10 becomes supportable.
