#!/usr/bin/env python3
"""A stand-in for Mojang's session and profile services, for tier 1 of the friends end-to-end test only.

Every game in a tier 1 run (the host, the friends) and the local lobby are pointed here
(-Dminecraft.api.session.host and -Dminecraft.api.services.host on the games; LOBBY_MOJANG_HAS_JOINED on the lobby),
so Online Mode stays ON and the real lock is tested: a joining game calls `join`, the host's game and the lobby ask
`hasJoined`, exactly as with Mojang. It holds no token and checks none. Never point a real player's game at it.

The test players named with --real are "real accounts": each gets a version-4 uuid (derived from its name, so every
run gives the same one), as Mojang gives a real account. Any other name is a made-up account: the version-3 uuid an
offline game gives that name. It answers:

  POST /session/minecraft/join                       204, recording (the profile, the serverId) for 30 s
  GET  /session/minecraft/hasJoined?username&serverId 200 {"id", "name", "properties": []} when that name's profile
                                                       joined that serverId (once), else 204
  GET  /session/minecraft/profile/<id>               200 the profile of a known id, else 204
  GET  /users/profiles/minecraft/<name>              200 {"id", "name"} for a real test player, else 404 (the
                                                       installer's name check, which asks api.mojang.com)
  GET  /minecraft/profile/lookup/name/<name>         the same (the game's own name lookup, on the services host)
  POST /minecraft/profile/lookup/bulk/byname         [{"id", "name"}, ...] for the real ones among the names
  GET  /discovery                                    authlib 10's (Minecraft 26.3's) services discovery: every
                                                       endpoint those games use, on this stand-in
                                                       (-Dminecraft.api.discovery.host=<base>/discovery)
  everything else                                    404

    python3 standin.py --real TestHost,TestFriend,TestStranger [--bind 127.0.0.1] [--port 8765]
Python 3.9, standard library only.
"""
import argparse, hashlib, http.server, json, sys, threading, time, urllib.parse, uuid

JOIN_TTL = 30
SALT = "moddy-friends-tier1:"


def real_uuid(name):
    """The version-4 uuid (32 hex) the stand-in gives the real test player `name`: the same in every run."""
    h = bytearray(hashlib.sha256((SALT + name.lower()).encode("utf-8")).digest()[:16])
    h[6] = (h[6] & 0x0F) | 0x40
    h[8] = (h[8] & 0x3F) | 0x80
    return uuid.UUID(bytes=bytes(h)).hex


def offline_uuid(name):
    """The version-3 uuid an offline game gives `name` (UUID.nameUUIDFromBytes("OfflinePlayer:" + name))."""
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest())
    h[6] = (h[6] & 0x0F) | 0x30
    h[8] = (h[8] & 0x3F) | 0x80
    return uuid.UUID(bytes=bytes(h)).hex


class Accounts:
    """Who exists, and who joined which serverId."""

    def __init__(self, real, clock=time.time):
        self.real = {n.lower(): n for n in real}
        self.clock = clock
        self.joined = {}                      # (profile hex, serverId) -> when
        self.lock = threading.Lock()

    def profile(self, name):
        """{"id", "name"} of a real test player (any case), else None."""
        n = self.real.get((name or "").lower())
        return {"id": real_uuid(n), "name": n} if n else None

    def uuid_for(self, name):
        p = self.profile(name)
        return p["id"] if p else offline_uuid(name)

    def by_id(self, hexid):
        for n in self.real.values():
            if real_uuid(n) == hexid:
                return {"id": hexid, "name": n}
        return None

    def join(self, profile_id, server_id):
        pid = str(profile_id or "").replace("-", "").lower()
        with self.lock:
            self.joined[(pid, str(server_id))] = self.clock()

    def has_joined(self, name, server_id):
        """The profile `name` joined `server_id` with in the last JOIN_TTL seconds (used up), else None."""
        pid = self.uuid_for(name)
        with self.lock:
            t = self.joined.pop((pid, str(server_id)), None)
        if t is None or self.clock() - t > JOIN_TTL:
            return None
        p = self.profile(name)
        return {"id": pid, "name": p["name"] if p else name, "properties": []}


def handler(acc, log=None):
    class H(http.server.BaseHTTPRequestHandler):
        def _send(self, code, body=None):
            data = json.dumps(body).encode("utf-8") if body is not None else b""
            self.send_response(code)
            if data:
                self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            if data:
                self.wfile.write(data)

        def _body(self):
            n = int(self.headers.get("Content-Length") or 0)
            raw = self.rfile.read(n) if n else b""
            try:
                return json.loads(raw.decode("utf-8")) if raw else None
            except ValueError:
                return None

        def do_POST(self):
            u = urllib.parse.urlparse(self.path)
            body = self._body()
            if u.path == "/session/minecraft/join" and isinstance(body, dict):
                acc.join(body.get("selectedProfile"), body.get("serverId"))
                self._send(204)
            elif u.path == "/minecraft/profile/lookup/bulk/byname" and isinstance(body, list):
                self._send(200, [p for p in (acc.profile(str(n)) for n in body[:10]) if p])
            else:
                self._send(404)

        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            q = urllib.parse.parse_qs(u.query)
            if u.path == "/session/minecraft/hasJoined":
                p = acc.has_joined((q.get("username") or [""])[0], (q.get("serverId") or [""])[0])
                self._send(200, p) if p else self._send(204)
            elif u.path.startswith("/session/minecraft/profile/"):
                p = acc.by_id(u.path.rsplit("/", 1)[-1].replace("-", "").lower())
                self._send(200, dict(p, properties=[])) if p else self._send(204)
            elif u.path.startswith("/users/profiles/minecraft/") or u.path.startswith("/minecraft/profile/lookup/name/"):
                p = acc.profile(urllib.parse.unquote(u.path.rsplit("/", 1)[-1]))
                self._send(200, p) if p else self._send(404, {"error": "not found"})
            elif u.path == "/player/attributes":
                # a Microsoft account's game asks this at start; multiplayer allowed, as for a player whose guardian
                # has allowed it
                self._send(200, PLAYER_ATTRIBUTES)
            elif u.path == "/discovery":
                self._send(200, discovery("http://" + (self.headers.get("Host") or "127.0.0.1")))
            elif u.path == "/publickeys":
                self._send(200, {"profilePropertyKeys": [], "playerCertificateKeys": []})
            else:
                self._send(404)

        def log_message(self, fmt, *args):
            # the path only: a query string carries a serverId, never a token, but there is no reason to keep it
            if log:
                log("standin: " + (fmt % args).split("?", 1)[0])

    return H


def discovery(base):
    """authlib 10's discovery document (DiscoveryResponse): each service's endpoints by name, every one on `base`."""
    def eps(**kw):
        return {"endpoints": {k: {"uri": base + v, "validUris": [base]} for k, v in kw.items()}}
    d = {"product": "minecraft",
         "authentication": eps(getPublicKeys="/publickeys"),
         "session": eps(join="/session/minecraft/join", verify="/session/minecraft/hasJoined",
                        getProfileById="/session/minecraft/profile/{profileId}"),
         "player": eps(getAttributes="/player/attributes"),
         "profiles": eps(getByName="/minecraft/profile/lookup/name/{name}",
                         getManyByName="/minecraft/profile/lookup/bulk/byname"),
         "telemetry": {"endpoints": {}}}
    return {"environment": "tier1-standin", "product": "minecraft", "discovery": d}


PLAYER_ATTRIBUTES = {
    "privileges": {"onlineChat": {"enabled": True}, "multiplayerServer": {"enabled": True},
                   "multiplayerRealms": {"enabled": False}, "telemetry": {"enabled": False},
                   "optionalTelemetry": {"enabled": False}},
    "profanityFilterPreferences": {"profanityFilterOn": False},
    "banStatus": {"bannedScopes": {}},
}


def serve(real, bind="127.0.0.1", port=8765, log=None):
    """Start the stand-in on a thread. -> (server, Accounts). port 0 picks a free port (server.server_address)."""
    acc = Accounts(real)
    srv = http.server.ThreadingHTTPServer((bind, port), handler(acc, log))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, acc


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--real", required=True, help="the real test players' names, comma-separated")
    ap.add_argument("--bind", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8765)
    a = ap.parse_args()
    out = lambda s: (sys.stdout.write(s + "\n"), sys.stdout.flush())
    acc = Accounts([n for n in a.real.split(",") if n])
    http.server.ThreadingHTTPServer((a.bind, a.port), handler(acc, out)).serve_forever()


if __name__ == "__main__":
    main()
