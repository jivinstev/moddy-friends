#!/usr/bin/env python3
"""A stand-in for Mojang's session service, for TEST clients only, so a LAN world opened by an offline test client
accepts an offline test guest without any Microsoft account.

Why it is needed: a world opened to LAN runs in online mode (the integrated server turns authentication on), so a
joining client must call the session service's `join` and the host must see it through `hasJoined`. A test client has
no real session, so the guest is refused with "Failed to log in: The authentication servers are currently not
reachable" (no network) or "Invalid session" (network, no account). Real players are signed in, so this is a property of
the test rig, not of friend play.

Both test clients are started with -Dminecraft.api.session.host and -Dminecraft.api.services.host pointing here
(authlib's own EnvironmentParser reads those two properties). It answers:
  POST /session/minecraft/join                 204 (any client may "join")
  GET  /session/minecraft/hasJoined?username=N 200 {"id": <the offline UUID of N>, "name": N, "properties": []}
  GET  /session/minecraft/profile/<id>         204
  everything else                              404
It holds no token and checks none. Never point a real player's game at it.

    python3 fake-session.py [--bind 10.99.0.1] [--port 8765]
Standard library only.
"""
import argparse, hashlib, http.server, json, sys, urllib.parse, uuid


def offline_uuid(name):
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest())
    h[6] = (h[6] & 0x0F) | 0x30
    h[8] = (h[8] & 0x3F) | 0x80
    return uuid.UUID(bytes=bytes(h)).hex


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

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        self.rfile.read(n)
        self._send(204 if self.path.startswith("/session/minecraft/join") else 404)

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        if u.path == "/session/minecraft/hasJoined":
            name = (urllib.parse.parse_qs(u.query).get("username") or [""])[0]
            self._send(200, {"id": offline_uuid(name), "name": name, "properties": []})
        elif u.path.startswith("/session/minecraft/profile/"):
            self._send(204)
        else:
            self._send(404)

    def log_message(self, fmt, *args):
        sys.stdout.write("fake-session: " + (fmt % args) + "\n")
        sys.stdout.flush()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bind", default="10.99.0.1")
    ap.add_argument("--port", type=int, default=8765)
    a = ap.parse_args()
    http.server.ThreadingHTTPServer((a.bind, a.port), H).serve_forever()


if __name__ == "__main__":
    main()
