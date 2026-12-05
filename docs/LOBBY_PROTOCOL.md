# The friends lobby: finding a friend's game without an invite link

Status: **approved by the owner (2026-12-04), building.** Decisions: F18 and F19 in `DECISIONS.md`.

## The problem it solves

e4all gives the host a new address every time they open a world to LAN, so today a family sends a new link every
session. With the lobby, a friend's Minecraft simply shows "ExamplePlayer is playing: Join" when someone who has added
them is hosting.

## What the lobby is, and what it is not

The lobby is a small web service at `friends.moddythewishwatch.com`. It does exactly one thing: **a host advertises its
current e4all address to a list of friends, and each of those friends can read it.**

It is NOT:

- **a relay.** No game, voice or pack traffic ever passes through it. Players connect to each other through e4all,
  exactly as today.
- **a friends service.** Friends lists are made, checked against Mojang and stored only on players' own computers
  (`friends.json`, FRIENDS_MOD_PLAN.md). The lobby sees a host's allow list only while that host is advertising, keeps
  it only in memory, and forgets it when the advertisement ends.
- **the gate.** The host's own game still decides who gets in (FRIENDS_MOD_PLAN.md, "The join rule"). Knowing an
  address does not let anyone in.
- **a record.** Nothing is written to disk or a database. No log line names a player, an address, an IP or a
  friendship (see "Logging").

## Who is who

| | |
|---|---|
| **host** | a player whose world is open to LAN through e4all |
| **friend** | a player on the host's friends list |
| **mutual friends** | each has the other on their list. A game is shown only to mutual friends (rule M) |
| **uuid** | a Minecraft account's id, 32 lowercase hex characters |

## Proving who you are: Mojang's own server-join check

Every Minecraft server checks a joining player this way, and the lobby does the same. The player's game tells
Mojang "I am joining server S", and the lobby asks Mojang "has this player joined S?". The answer is the player's real
uuid. The lobby never sees a password or a login token; the game makes the call to Mojang itself, as it does when
joining any server.

1. `POST /v1/challenge` returns a random `nonce` (32 hex characters), valid for 60 seconds and usable once.
2. The game computes `serverId` = Minecraft's server hash of `"moddy-lobby" + nonce` and calls Mojang's session
   server (`joinServer`), exactly as for a server join. The server hash is the SHA-1 of the UTF-8 text read as a signed
   two's-complement big-endian number, in lowercase hex with a leading `-` when negative and no leading zeros (Java's
   `new BigInteger(digest).toString(16)`; `server_hash` in `lobby/client.py`).
3. `POST /v1/session {name, nonce}` (`name` matches `^[A-Za-z0-9_]{1,16}$`): the lobby calls Mojang's
   `hasJoined?username=<name>&serverId=<serverId>`. The nonce is spent by this call whatever its outcome.
   - **Success:** it returns `{token}`, a random 32-byte bearer token (64 hex characters) held in memory, valid for 30
     minutes, bound to that uuid and to the name as Mojang spells it.
   - **Failure:** the same error for every reason (see "Failures look the same").

An offline account cannot pass this step, so it can neither advertise nor look.

## The four calls

All are `POST` over HTTPS with JSON bodies. **No identifier is ever in a URL**: URLs are what web servers and proxies
log by default.

| call | body | answer |
|---|---|---|
| `/v1/advertise` | `token`, `address` (must match `^[a-z0-9-]{1,63}(\.[a-z0-9-]{1,63})*\.e4mc\.link$`), `port` (1–65535), `mc` (a Minecraft version: `^(1\.[0-9]{1,2}(\.[0-9]{1,2})?\|[2-9][0-9]\.[0-9]{1,2}(\.[0-9]{1,2})?)$`), `amp` (AutoModpack certificate fingerprint, 64 lowercase hex characters, optional), `allow` (1–200 uuids) | `{}` |
| `/v1/withdraw` | `token` | `{}` |
| `/v1/games` | `token` | `{games: [{host, name, address, port, mc, amp}]}`: every live advertisement whose `allow` holds the caller, except the caller's own; `amp` is `null` when the host gave none |
| `/v1/challenge`, `/v1/session` | as above | as above |

- **One advertisement per host.** A new advertise replaces the old one.
- **Advertisements expire after 120 seconds** unless renewed. The host's game renews every 60 seconds while the world
  is open, and withdraws when it closes. A crashed game's advertisement is gone within two minutes.
- **There is no call that takes another player's uuid.** Nobody can ask "is X hosting?" or "is X friends with Y?".
  A player can only ask "which games am I invited to?", and the answer only ever names hosts who listed them.
- `name` in an answer is the name the lobby got from Mojang when the host signed in, so it cannot be faked.
- **A body is exactly the call's fields**: a missing, extra or repeated field, a wrong type (a port given as text or
  `true`), `NaN`, a body over 16 KiB or a `Content-Type` other than `application/json` is a refusal. `/v1/challenge`
  takes `{}`.
- `GET /healthz` answers `{"ok":true}` (padded) for the platform, and nothing else.
- The reference client, which the mod's client follows, is `lobby/client.py`; the service is `lobby/lobby.py`.

## Rule M: shown only to mutual friends

The friend's game receives every advertisement that lists them, then **shows only hosts on its own friends list**.
Everything else is dropped silently, never shown, and never acknowledged. A stranger who adds a child to their allow
list therefore never appears in the child's game. Rule M runs on the friend's computer, so the lobby never learns the
friend's own list.

## Failures look the same

- **To a player looking for a game.** "ExamplePlayer isn't hosting a game you can join right now." This is the same
  message whether ExamplePlayer has no advertisement, hasn't listed you, isn't on your own list, is offline, or has
  never used Moddy. The lobby's answer to `/v1/games` is a list, so a missing host looks identical in every case.
- **From the lobby.** Every refusal is HTTP 403 with the same body, `{"error":"no"}`: a bad, expired or spent nonce,
  a failed Mojang check, an unknown or expired token, an invalid field.
  - Answers are padded to a fixed size (a 4 KiB bucket, or the next multiple of 4 KiB), so length doesn't reveal a
    result. The padding is a field, `"pad"`, whose value is a string of `.` characters; a client ignores it. A refusal
    is therefore exactly 4096 bytes, identical every time.
  - `/v1/games` does the same work whatever the answer: one in-memory lookup keyed by the caller.
- **At the host's door.** Someone who reaches the host's address without being on the list gets one generic refusal:
  "You can't join this game." It replaced the earlier "<host> hasn't added you as a friend yet", which named the host to a
  stranger.
  - The host's own game still tells the host, privately, that someone not on the list tried, with [Add as friend].
  - A friend who has the host but isn't on the host's list yet simply doesn't see the game. Adding friends is something
    families arrange between themselves, in person or through their own messengers.

## What the lobby keeps, and for how long

| what | where | how long |
|---|---|---|
| nonce | memory | 60 s or one use |
| token → uuid, name | memory | 30 min |
| advertisement: host uuid, name, address, port, mc, amp, allow list | memory | 120 s after the last renewal, or until withdrawn |

- Uuids in memory are stored as HMAC-SHA256 under a key the process makes at start and never writes anywhere. A crash
  dump or a debugger attached to the process therefore shows no raw uuid or friendship. The one uuid an answer must
  carry, the host's own (`host`, which the friend's game checks against its list for rule M), is held sealed: XORed
  with an HMAC of a random salt under the same key, opened only to build an answer. Tokens and rate-limit keys are held
  as HMACs too.
- A restart forgets everything. Hosts re-advertise within 60 seconds and players sign in again.
- It runs as **one instance**, so no shared store is needed.

## Logging: operational only

- **The platform's request logs are turned off for this service.** On Cloud Run, a log exclusion drops them before
  they are stored. They would otherwise hold IP addresses, and an IP address is a persistent identifier under COPPA.
- **The service's own log lines carry counts and errors only:** advertisements live, calls per minute, refusals per
  minute, Mojang errors, latency. Never a uuid, a name, an address, an IP, a token or a nonce.
- A test fails the build if a log call in the service is given any of those values.
- Rate limits are kept in memory: per token, and per source IP in a counter that is never logged and forgotten within
  a minute. Per minute: 240 calls and 30 sign-in calls from one address, 30 calls with one token; over a limit is the
  same refusal. On Cloud Run the source address is the **last** hop of `X-Forwarded-For`, the one the platform's front
  end appends (the earlier hops are whatever the caller sent, so counting the first would let anyone pick their own).

(Not legal advice. The owner should confirm the COPPA position with counsel before launch.)

## The friend's side: joining with no invite link

1. The friend's game signs in to the lobby when the multiplayer screen opens, and polls `/v1/games` every 30 seconds
   while that screen is open.
2. Mutual friends' games appear at the top of the server list: face, name, Minecraft version, and a Join button.
3. Join connects to the advertised address through e4all.
4. `amp` is the host's AutoModpack fingerprint. Moddy Friends approves the new address in AutoModpack only when this
   fingerprint matches the one AutoModpack already saved for the host's pack (the same rule as the invite link), so
   there is no certificate screen and no "New server address" screen.
5. A game on another Minecraft version is shown greyed, with "Playing on 1.21.4".

## The host's side

When e4all reports its domain and Moddy Friends has pointed AutoModpack at it, the host's game advertises
`allow` = the uuids in its `friends.json`. It renews every 60 seconds and re-advertises whenever the list changes. It
withdraws when the world closes or the game quits. A Friends setting, "Let my friends see when I'm playing", is on by
default and lets a host stay unlisted.

## What it costs to run

One small container that scales to zero, on the existing cloud project, under the site's domain. No database, no
bucket, no new kind of resource beyond the service and its log exclusion.

## Versions

- **The lobby is a Moddy service.** Long term it is offered only on Minecraft 1.21.8 and newer, and it needs Moddy
  installed (F19).
- **For now,** Moddy Friends talks to the lobby on every version it supports. The earlier versions keep working, and
  the invite link remains a fallback for a family that turns the lobby off.

## Old copies keep working (#11)

Players update Moddy Friends at different times, and the two copies in a game never talk to each other: they meet only
through the lobby's calls, the invite (`address#amp1=<fingerprint>`) and the friends file (`schema: 1`). So a lobby
change must never break a copy that is already out there.

- **Changes add; they never break.** The lobby keeps accepting every request a released copy sends and keeps every
  answer field a released copy reads. A new request field is optional, accepted by the lobby before any copy sends it
  (the lobby refuses unknown fields). A breaking change is a new call version (`/v2/...`), with `/v1` kept working.
- **CI proves it on every pull request**: `tools/lobby-compat.py` (the `lobby-compat` job) downloads every released
  Moddy Friends jar, pre-releases included, plus this checkout's `mod/` lobby code, and drives this checkout's lobby
  with each one's own code (`lobby/compat/OldCopy.java`): sign-in with that copy's server id, advertise with and
  without a fingerprint, the friend reading the game back field for field, withdraw. Its `--self-test` shows it fails
  a lobby that renames an answer field or requires a new request field.
- **If it fails:** change the lobby so the old copy works again (an optional field, a second call version). If a
  break is really needed, it is the longer-term plan in #11, not a quiet change: the lobby tells each copy the newest
  and the minimum Moddy Friends version (new optional answer fields that old copies ignore), the game asks a player
  who is behind to run the installer again, and a copy below the minimum stops advertising and listing games and says
  why. The minimum is raised only for a safety fix.

## How the install model simplifies (proposal, for discussion)

With the lobby there is no invite to make, send or read. So:

| today | with the lobby |
|---|---|
| a host flow and a join flow in the installer | **one install for everyone**: every player can host and join |
| the host makes an invite link; the friend pastes it | the friend's game shows the host's game; press Join |
| the join link and its page on the site | not needed; the site keeps the download page |
| the installer writes e4all and AutoModpack settings | the mod sets them at run time; the installer writes no settings |
| a guest profile per host (F4) | one "Play with friends" profile per Minecraft version; AutoModpack keeps each host's pack apart, and its "keep your own mods" behaviour protects the player's own mods |
| friends added in the installer or in the game | in the game (the installer's screen can stay as a convenience) |

Long term, with F19 and Moddy required, the installer becomes "install Moddy for my Minecraft, with friend play",
and Moddy Friends may become part of Moddy.

Two things need measuring before F4 is retired:

- whether AutoModpack keeps two hosts' packs apart in one profile;
- what happens when a friend joins a host whose pack differs from the last host's.

## Decided (owner, 2026-12-04)

1. **Rule M:** a game is shown only to mutual friends.
2. **The host's door** refuses everyone not on the list with the one generic line, "You can't join this game."; the host
   is told privately, with [Add as friend].
3. **A separate small service, `moddy-lobby`**, with its own log exclusion and nothing else in it.
4. **The mod makes Mojang's server-join check**, as a server join does; the token never leaves the game.

And after the review of the built lobby (owner, 2026-12-04, F20):

5. **A one-sided listing stays as it is**: when a host lists a friend who has not listed the host, the lobby still
   answers that friend with the advertisement, and rule M hides it in the friend's game. The lobby cannot tell the two
   cases apart without learning the friend's list.
6. **AutoModpack's own first-join screens stay.** They are its own and explain what it is about to download.
7. **One refusal line at the host's door** for every reason (a made-up account, an unreadable list, not on the list):
   "You can't join this game."
8. **No name, account id, address or invite in the game's log.** Joins are logged as their verdict, AutoModpack's
   approvals as counts.
