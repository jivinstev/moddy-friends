# The friends lobby

The service behind "ExamplePlayer is playing: Join": a host's game advertises its current e4all address to a list of
friends, and each friend's game reads the advertisements that name it. The protocol, and why it is shaped this way, is
[`docs/LOBBY_PROTOCOL.md`](../docs/LOBBY_PROTOCOL.md) (decisions F18 and F19 in `docs/DECISIONS.md`). It runs at
`friends.moddythewishwatch.com`.

| file | what it is |
|---|---|
| `lobby.py` | the service: one process, Python 3.12 standard library only, all state in memory |
| `client.py` | a reference client: the wire format in the fewest lines, for the mod's own client and the tests |
| `test_lobby.py` | the tests, offline (Mojang is faked) |
| `Dockerfile` | `python:3.12-slim` pinned by digest, a non-root user, nothing installed |

## What it keeps

Everything is in memory and a restart forgets it all. Hosts re-advertise within 60 seconds and players sign in again.

| what | how long | how it is held |
|---|---|---|
| a sign-in nonce | 60 s, or one use (a failed sign-in spends it too) | the nonce |
| a token | 30 min | keyed by an HMAC of the token: the HMAC of the player's uuid, the uuid sealed, the name Mojang gave |
| an advertisement | 120 s after its last renewal, or until withdrawn; one per host | keyed by the HMAC of the host's uuid: the host's name, address, port, Minecraft version, AutoModpack fingerprint, the allow list as HMACs, the host's uuid sealed |
| rate counters | the current minute | keyed by HMACs of the token and of the caller's address |

The HMAC key is 32 random bytes the process makes at start and never writes anywhere, so a crash dump shows no raw
uuid, token or friendship. The one uuid an answer must carry, the host's own (a friend's game checks it against its own
friends list, rule M), is sealed: XORed with an HMAC of a random salt under the same key, and opened only to build an
answer.

## What it logs

Counts and errors only, as JSON lines on stdout (Cloud Logging reads `severity`):

- `start`, with the port;
- `stats`, once a minute when anything happened: advertisements and tokens live, calls, refusals, rate-limited calls,
  sign-ins, Mojang calls and errors, median and slowest latency in milliseconds;
- `mojang_error` when Mojang could not be asked, and `handler_error` when a bug escaped a handler (never its message).

Never a uuid, a name, an address, an IP, a token or a nonce. Every line goes through one function, `log()`, which takes
an event from a fixed list and small non-negative integers by fixed names; the library's own request and error logging
is switched off. `test_lobby.py` fails if anything else in `lobby.py` writes a line, if `log()` accepts anything else,
or if a whole session with every kind of failure prints any of those values. The platform's request logs, which would
hold IP addresses, are dropped by a log exclusion before they are stored (set up with the service, outside this
repository).

## Refusals

Every refusal is HTTP 403 with the same 4096 bytes: `{"error":"no","pad":"...."}`. Every answer, refusal or not, is
padded with its `pad` field to a whole number of 4 KiB, so its length says nothing. A rate limit, an unknown path, a
`GET` of a call, a query string, a body over 16 KiB, a body that is not exactly the call's fields (or has a field twice)
are refusals like any other.

Rate limits, per minute: 240 calls and 30 sign-in calls (`/v1/challenge`, `/v1/session`) from one address, and 30 calls
with one token. Behind the platform's front end the caller's address is the last hop of `X-Forwarded-For`
(`LOBBY_PROXY_HOPS=1`, set in the Dockerfile): the earlier hops are whatever the caller sent.

## Run it locally

```bash
python3 lobby/lobby.py                                       # listens on $PORT, default 8080
python3 -m unittest discover -s lobby -v                     # the tests (about 2 s, offline)
curl -s -X POST -H 'Content-Type: application/json' -d '{}' localhost:8080/v1/challenge
```

Locally `LOBBY_PROXY_HOPS` is 0 and the socket's peer is the address counted. A real sign-in needs Mojang's
`joinServer` call for a real account, which the game makes; `client.py`'s `sign_in` takes it as a callback and never
handles an account token.
