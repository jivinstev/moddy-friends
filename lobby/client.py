"""A reference client for the friends lobby (docs/LOBBY_PROTOCOL.md): the wire format, in the fewest lines.

The mod's own client (in Java) follows this one; the lobby's tests drive the service through it. Python standard
library only.

    c = LobbyClient("https://friends.moddythewishwatch.com")
    c.sign_in("ExamplePlayer", join)          # join(server_id) makes Mojang's joinServer call: see below
    c.advertise("abc.e4mc.link", 25565, "1.21.8", ["<uuid>", ...], amp="<64 hex>")
    c.games()                                 # [{"host", "name", "address", "port", "mc", "amp"}, ...]
    c.withdraw()

Signing in proves the account through Mojang's own server-join check. `join` is the caller's: given the serverId this
client computed, it must make Mojang's joinServer call for the signed-in account, exactly as the game does when it
joins a server. This client never sees, asks for or holds an account token; in the game the mod makes that call, and
in the lobby's tests a fake Mojang stands in for it.

Every refusal raises Refused, with no reason: the lobby gives none.
"""
import hashlib
import json
import urllib.error
import urllib.request

SERVER_ID_PREFIX = "moddy-lobby"


def server_hash(text):
    """Minecraft's server hash: SHA-1 read as a signed two's-complement number, lowercase hex, '-' when negative."""
    n = int.from_bytes(hashlib.sha1(text.encode("utf-8")).digest(), "big", signed=True)
    return format(n, "x") if n >= 0 else "-" + format(-n, "x")


def server_id(nonce):
    """The serverId for a lobby sign-in: the server hash of "moddy-lobby" + nonce."""
    return server_hash(SERVER_ID_PREFIX + nonce)


class Refused(Exception):
    """The lobby said no (HTTP 403, {"error":"no"}). It never says why."""


class LobbyClient:
    def __init__(self, base, timeout=10):
        self.base = base.rstrip("/")
        self.timeout = timeout
        self.token = None

    def call(self, path, body):
        """POST JSON to path; the answer without its padding field. Refused on a 403."""
        data = json.dumps(body).encode("utf-8")
        req = urllib.request.Request(self.base + path, data=data, method="POST",
                                     headers={"Content-Type": "application/json", "User-Agent": "moddy-lobby-client"})
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                raw = r.read()
        except urllib.error.HTTPError as e:
            if e.code == 403:
                raise Refused() from None
            raise
        out = json.loads(raw.decode("utf-8"))
        out.pop("pad", None)
        return out

    def challenge(self):
        return self.call("/v1/challenge", {})["nonce"]

    def session(self, name, nonce):
        self.token = self.call("/v1/session", {"name": name, "nonce": nonce})["token"]
        return self.token

    def sign_in(self, name, join):
        """Challenge, Mojang's joinServer through `join(server_id)`, then the session. Returns the token."""
        nonce = self.challenge()
        join(server_id(nonce))
        return self.session(name, nonce)

    def advertise(self, address, port, mc, allow, amp=None):
        body = {"token": self.token, "address": address, "port": port, "mc": mc, "allow": list(allow)}
        if amp is not None:
            body["amp"] = amp
        self.call("/v1/advertise", body)

    def withdraw(self):
        self.call("/v1/withdraw", {"token": self.token})

    def games(self):
        return self.call("/v1/games", {"token": self.token})["games"]
