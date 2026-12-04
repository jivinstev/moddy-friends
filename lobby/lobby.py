"""The friends lobby: a host advertises its current e4all address to a list of friends; each friend can read it.

The protocol is docs/LOBBY_PROTOCOL.md. One process, Python standard library only, every piece of state in memory.

    python3 lobby/lobby.py                    # listens on $PORT (default 8080), on every interface

What it keeps (all in memory, gone at restart):
    nonces          60 s or one use
    tokens          30 min; keyed by an HMAC of the token, holding an HMAC of the uuid, the uuid sealed, and the Mojang name
    advertisements  120 s after the last renewal; keyed by an HMAC of the host's uuid; the allow list as HMACs; the
                    host's own uuid (which an answer must carry) sealed under the same per-process key
    rate counters   one minute, keyed by HMACs of the token and of the source address

What it logs: counts and errors only, through log() alone (see LOGGING below). A test fails the build if anything else
in this file writes a log line or if log() is given anything but an event name and small integers.
"""
import enum
import hashlib
import hmac
import json
import os
import re
import secrets
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# --- the protocol's numbers -------------------------------------------------------------------------------------
NONCE_TTL = 60
TOKEN_TTL = 30 * 60
AD_TTL = 120
ALLOW_MAX = 200
BODY_MAX = 16 * 1024          # 200 uuids are ~7 KiB of JSON
BUCKET = 4096                 # every answer is padded to a multiple of this
PAD_FIELD = "pad"             # the padding's field name; its value is a string of "." and means nothing
SERVER_ID_PREFIX = "moddy-lobby"
MOJANG_HAS_JOINED_DEFAULT = "https://sessionserver.mojang.com/session/minecraft/hasJoined"
# Mojang's hasJoined, unless LOBBY_MOJANG_HAS_JOINED names another: the end-to-end test's session stand-in
# (tests/e2e/friends). Production sets nothing and asks Mojang.
MOJANG_HAS_JOINED = os.environ.get("LOBBY_MOJANG_HAS_JOINED") or MOJANG_HAS_JOINED_DEFAULT
MOJANG_TIMEOUT = 5

# Caps on what memory can hold, so a flood cannot grow the process without bound. Reaching one is a refusal.
NONCES_MAX = 50_000
TOKENS_MAX = 100_000
ADS_MAX = 20_000

# Rate limits, per fixed one-minute window. A refused call is the same 403 as every other refusal.
RATE_WINDOW = 60
RATE_PER_IP = 240             # every call from one source address (a household behind one router)
RATE_PER_IP_SIGNIN = 30       # /v1/challenge and /v1/session from one source address
RATE_PER_TOKEN = 30           # calls made with one token (the game polls every 30 s and renews every 60 s)

# --- field rules ----------------------------------------------------------------------------------------------
HEX32 = re.compile(r"[0-9a-f]{32}\Z")
HEX64 = re.compile(r"[0-9a-f]{64}\Z")
NAME = re.compile(r"[A-Za-z0-9_]{1,16}\Z")
ADDRESS = re.compile(r"[a-z0-9-]{1,63}(\.[a-z0-9-]{1,63})*\.e4mc\.link\Z")
ADDRESS_MAX = 253
MC = re.compile(r"(1\.[0-9]{1,2}(\.[0-9]{1,2})?|[2-9][0-9]\.[0-9]{1,2}(\.[0-9]{1,2})?)\Z")


def server_hash(text):
    """Minecraft's server hash: SHA-1 of the text, read as a signed two's-complement big-endian number, in lowercase
    hex with a leading '-' when negative and no leading zeros (Java's new BigInteger(digest).toString(16))."""
    n = int.from_bytes(hashlib.sha1(text.encode("utf-8")).digest(), "big", signed=True)
    return format(n, "x") if n >= 0 else "-" + format(-n, "x")


def server_id(nonce):
    """The serverId the game sends to Mojang's joinServer and the lobby asks hasJoined about."""
    return server_hash(SERVER_ID_PREFIX + nonce)


# --- LOGGING ----------------------------------------------------------------------------------------------------
class Ev(enum.Enum):
    """Every log line the service can write. A line is an event name and integer counts, nothing else."""
    START = "start"
    STATS = "stats"                   # once a minute, when anything happened in it
    MOJANG_ERROR = "mojang_error"     # Mojang did not answer, or answered something unexpected
    HANDLER_ERROR = "handler_error"   # a bug: an exception escaped a handler (its message is never logged)


COUNTS = frozenset({
    "port", "ads_live", "tokens_live", "calls", "refusals", "rate_limited", "signins", "mojang_calls",
    "mojang_errors", "latency_ms_p50", "latency_ms_max", "status",
})
COUNT_MAX = 10 ** 9   # a count is small: a uuid, a token or an address cannot be smuggled in as one integer


def log(event, **counts):
    """The ONLY function in this file that writes a log line. It takes an Ev and integer counts by known names."""
    if not isinstance(event, Ev):
        raise TypeError("log() takes an Ev")
    for k, v in counts.items():
        if k not in COUNTS or type(v) is not int or not 0 <= v < COUNT_MAX:
            raise ValueError("log() takes known counts as small non-negative integers")
    line = {"severity": "ERROR" if event in (Ev.MOJANG_ERROR, Ev.HANDLER_ERROR) else "INFO", "event": event.value}
    line.update(sorted(counts.items()))
    sys.stdout.write(json.dumps(line) + "\n")
    sys.stdout.flush()


# --- refusals and padding ---------------------------------------------------------------------------------------
class Refused(Exception):
    """Every refusal, whatever the reason. It carries no reason on purpose: the answer is always the same."""


def padded(obj):
    """obj as JSON with a padding field, so its length is a whole number of BUCKETs (at least one)."""
    body = dict(obj)
    body[PAD_FIELD] = ""
    raw = json.dumps(body, separators=(",", ":"), ensure_ascii=True)
    target = max(BUCKET, -(-len(raw) // BUCKET) * BUCKET)
    body[PAD_FIELD] = "." * (target - len(raw))
    out = json.dumps(body, separators=(",", ":"), ensure_ascii=True).encode("ascii")
    assert len(out) == target
    return out


REFUSAL = padded({"error": "no"})


# --- the state --------------------------------------------------------------------------------------------------
class Ad:
    __slots__ = ("host_sealed", "name", "address", "port", "mc", "amp", "allow", "expires")


class Lobby:
    """All the state, behind one lock. Every uuid it holds is an HMAC under a key made here and never written out;
    the one exception, the host's own uuid an answer must carry, is held sealed under the same key."""

    def __init__(self, has_joined, clock=time.monotonic):
        self._key = secrets.token_bytes(32)
        self._has_joined = has_joined
        self._clock = clock
        self._lock = threading.Lock()
        self._nonces = {}          # nonce -> expires
        self._tokens = {}          # H(token) -> (H(uuid), sealed uuid, name, expires)
        self._ads = {}             # H(host uuid) -> Ad
        self._invited = {}         # H(friend uuid) -> set of H(host uuid): /v1/games is one lookup keyed by the caller
        self._rate = {}            # H(kind, key) -> count, this window
        self._rate_window = -1
        self._swept = None
        self.stats = Stats()

    # keyed hashes, with a label each so a token's hash can never equal a uuid's
    def _h(self, label, data):
        return hmac.new(self._key, label + b"\0" + data, hashlib.sha256).digest()

    def _uuid_h(self, uuid_hex):
        return self._h(b"uuid", bytes.fromhex(uuid_hex))

    def _seal(self, uuid_hex):
        salt = secrets.token_bytes(16)
        pad = self._h(b"seal", salt)[:16]
        return salt + bytes(a ^ b for a, b in zip(bytes.fromhex(uuid_hex), pad))

    def _unseal(self, sealed):
        salt, body = sealed[:16], sealed[16:]
        pad = self._h(b"seal", salt)[:16]
        return bytes(a ^ b for a, b in zip(body, pad)).hex()

    # rate limits: fixed one-minute windows, forgotten as each window ends
    def rate(self, kind, key, limit):
        now = self._clock()
        with self._lock:
            window = int(now // RATE_WINDOW)
            if window != self._rate_window:
                self._rate.clear()
                self._rate_window = window
            k = self._h(b"rate", kind.encode("ascii") + b"\0" + key)
            n = self._rate.get(k, 0) + 1
            self._rate[k] = n
        if n > limit:
            self.stats.add("rate_limited")
            raise Refused()

    def sweep(self):
        """Forget every nonce, token and advertisement whose time is up (at most once a second; every read also
        checks the time itself, so a late sweep never shows anything stale)."""
        now = self._clock()
        with self._lock:
            if self._swept is not None and now - self._swept < 1:
                return
            self._swept = now
            for n in [n for n, exp in self._nonces.items() if exp <= now]:
                del self._nonces[n]
            for t in [t for t, rec in self._tokens.items() if rec[3] <= now]:
                del self._tokens[t]
            for h in [h for h, ad in self._ads.items() if ad.expires <= now]:
                self._drop_ad(h)

    def _drop_ad(self, host_h):
        ad = self._ads.pop(host_h, None)
        if ad is None:
            return
        for f in ad.allow:
            hosts = self._invited.get(f)
            if hosts is not None:
                hosts.discard(host_h)
                if not hosts:
                    del self._invited[f]

    def counts(self):
        with self._lock:
            return len(self._ads), len(self._tokens)

    # --- the calls ---
    def challenge(self, body):
        fields(body, set())
        nonce = secrets.token_hex(16)
        now = self._clock()
        with self._lock:
            if len(self._nonces) >= NONCES_MAX:
                raise Refused()
            self._nonces[nonce] = now + NONCE_TTL
        return {"nonce": nonce}

    def session(self, body):
        fields(body, {"name", "nonce"})
        name, nonce = body["name"], body["nonce"]
        if not isinstance(name, str) or not NAME.match(name) or not isinstance(nonce, str) or not HEX32.match(nonce):
            raise Refused()
        now = self._clock()
        with self._lock:
            expires = self._nonces.pop(nonce, None)     # spent now, whatever happens next
        if expires is None or expires <= now:
            raise Refused()
        self.stats.add("mojang_calls")
        try:
            who = self._has_joined(name, server_id(nonce))
        except MojangError:
            self.stats.add("mojang_errors")
            log(Ev.MOJANG_ERROR)
            raise Refused()
        if who is None:
            raise Refused()
        uuid, real_name = who
        if not HEX32.match(uuid) or not NAME.match(real_name) or real_name.lower() != name.lower():
            raise Refused()
        token = secrets.token_hex(32)
        with self._lock:
            if len(self._tokens) >= TOKENS_MAX:
                raise Refused()
            self._tokens[self._h(b"token", token.encode("ascii"))] = (
                self._uuid_h(uuid), self._seal(uuid), real_name, now + TOKEN_TTL)
        self.stats.add("signins")
        return {"token": token}

    def _caller(self, body):
        token = body.get("token")
        if not isinstance(token, str) or not HEX64.match(token):
            raise Refused()
        self.rate("token", token.encode("ascii"), RATE_PER_TOKEN)
        now = self._clock()
        with self._lock:
            rec = self._tokens.get(self._h(b"token", token.encode("ascii")))
        if rec is None or rec[3] <= now:
            raise Refused()
        return rec

    def advertise(self, body):
        fields(body, {"token", "address", "port", "mc", "allow"}, optional={"amp"})
        uuid_h, sealed, name, _ = self._caller(body)
        address, port, mc, amp, allow = body["address"], body["port"], body["mc"], body.get("amp"), body["allow"]
        if not isinstance(address, str) or len(address) > ADDRESS_MAX or not ADDRESS.match(address):
            raise Refused()
        if type(port) is not int or not 1 <= port <= 65535:
            raise Refused()
        if not isinstance(mc, str) or not MC.match(mc):
            raise Refused()
        if amp is not None and (not isinstance(amp, str) or not HEX64.match(amp)):
            raise Refused()
        if not isinstance(allow, list) or not 1 <= len(allow) <= ALLOW_MAX:
            raise Refused()
        if not all(isinstance(u, str) and HEX32.match(u) for u in allow):
            raise Refused()
        hashed = frozenset(self._uuid_h(u) for u in allow)
        with self._lock:
            old = self._ads.get(uuid_h)
            if old is None and len(self._ads) >= ADS_MAX:
                raise Refused()
            ad = Ad()
            ad.host_sealed = sealed          # the caller's own uuid, from its sign-in, sealed
            ad.name, ad.address, ad.port, ad.mc, ad.amp = name, address, port, mc, amp
            ad.allow = hashed
            ad.expires = self._clock() + AD_TTL
            self._drop_ad(uuid_h)
            self._ads[uuid_h] = ad
            for f in hashed:
                self._invited.setdefault(f, set()).add(uuid_h)
        return {}

    def withdraw(self, body):
        fields(body, {"token"})
        uuid_h = self._caller(body)[0]
        with self._lock:
            self._drop_ad(uuid_h)
        return {}

    def games(self, body):
        fields(body, {"token"})
        uuid_h = self._caller(body)[0]
        now = self._clock()
        out = []
        with self._lock:
            for host_h in self._invited.get(uuid_h, ()):     # the one lookup, keyed by the caller
                ad = self._ads.get(host_h)
                if ad is None or ad.expires <= now or host_h == uuid_h:
                    continue
                out.append({"host": self._unseal(ad.host_sealed), "name": ad.name, "address": ad.address,
                            "port": ad.port, "mc": ad.mc, "amp": ad.amp})
        out.sort(key=lambda g: (g["name"].lower(), g["host"]))
        return {"games": out}


def fields(body, required, optional=frozenset()):
    """The body is a JSON object holding exactly the required keys and nothing beyond the optional ones."""
    if not isinstance(body, dict):
        raise Refused()
    keys = set(body)
    if not required <= keys or not keys <= (required | set(optional)):
        raise Refused()


class Stats:
    """Counts for the once-a-minute STATS line. Only integers; nothing that names anyone."""

    def __init__(self):
        self._lock = threading.Lock()
        self._c = {}
        self._lat = []

    def add(self, name, n=1):
        with self._lock:
            self._c[name] = self._c.get(name, 0) + n

    def latency(self, ms):
        with self._lock:
            if len(self._lat) < 100_000:
                self._lat.append(ms)

    def take(self):
        with self._lock:
            c, lat = self._c, sorted(self._lat)
            self._c, self._lat = {}, []
        if lat:
            c["latency_ms_p50"] = lat[len(lat) // 2]
            c["latency_ms_max"] = lat[-1]
        return c


# --- Mojang -----------------------------------------------------------------------------------------------------
class MojangError(Exception):
    pass


def mojang_has_joined(name, sid):
    """Ask Mojang whether `name` joined server `sid`. (uuid, name) when it did, None when it did not; MojangError when
    Mojang could not be asked. This is the same call every Minecraft server makes when a player joins it."""
    url = MOJANG_HAS_JOINED + "?" + urllib.parse.urlencode({"username": name, "serverId": sid})
    req = urllib.request.Request(url, headers={"User-Agent": "moddy-lobby"})
    try:
        with urllib.request.urlopen(req, timeout=MOJANG_TIMEOUT) as r:
            if r.status == 204:
                return None
            if r.status != 200:
                raise MojangError()
            data = json.loads(r.read(65536).decode("utf-8"))
    except (urllib.error.URLError, OSError, ValueError):     # HTTPError is a URLError
        raise MojangError() from None
    if not isinstance(data, dict) or not isinstance(data.get("id"), str) or not isinstance(data.get("name"), str):
        raise MojangError()
    return data["id"].lower(), data["name"]


# --- HTTP -------------------------------------------------------------------------------------------------------
ROUTES = {"/v1/challenge": "challenge", "/v1/session": "session", "/v1/advertise": "advertise",
          "/v1/withdraw": "withdraw", "/v1/games": "games"}
SIGNIN = {"/v1/challenge", "/v1/session"}


def _strict_object(pairs):
    out = {}
    for k, v in pairs:
        if k in out:
            raise ValueError("duplicate key")
        out[k] = v
    return out


def _no_constants(_):
    raise ValueError("NaN or Infinity")


class Handler(BaseHTTPRequestHandler):
    def version_string(self):
        return "lobby"
    protocol_version = "HTTP/1.1"
    timeout = 10                       # a slow client cannot hold a thread

    # BaseHTTPRequestHandler writes the client's address and the request line to stderr: never.
    def log_message(self, *args):
        pass

    def log_request(self, *args):
        pass

    def log_error(self, *args):
        pass

    def _send(self, status, body):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _source(self):
        """The caller's address, for the per-address rate limit only: the hop the platform's front end added
        (LOBBY_PROXY_HOPS counts hops from the right of X-Forwarded-For), else the socket's peer."""
        hops = self.server.proxy_hops
        if hops > 0:
            xff = [p.strip() for p in (self.headers.get("X-Forwarded-For") or "").split(",") if p.strip()]
            if len(xff) >= hops:
                return xff[-hops].encode("utf-8", "replace")[:64]
        return self.client_address[0].encode("ascii", "replace")

    def do_GET(self):
        self.close_connection = True
        if self.path == "/healthz":
            self._send(200, padded({"ok": True}))
        else:
            self._send(403, REFUSAL)

    def do_POST(self):
        self.close_connection = True
        lobby = self.server.lobby
        start = time.monotonic()
        lobby.stats.add("calls")
        status = 403
        try:
            out = self._post(lobby)
            body, status = padded(out), 200
        except Refused:
            body = REFUSAL
        except Exception:                                  # a bug: say so in a count, never in the exception's words
            log(Ev.HANDLER_ERROR)
            body = REFUSAL
        if status != 200:
            lobby.stats.add("refusals")
        lobby.stats.latency(int((time.monotonic() - start) * 1000))
        self._send(status, body)

    def _post(self, lobby):
        route = ROUTES.get(self.path)
        source = self._source()
        lobby.rate("ip", source, RATE_PER_IP)
        if route is None:
            raise Refused()
        if self.path in SIGNIN:
            lobby.rate("ip-signin", source, RATE_PER_IP_SIGNIN)
        ctype = (self.headers.get("Content-Type") or "").split(";")[0].strip().lower()
        if ctype != "application/json":
            raise Refused()
        try:
            length = int(self.headers.get("Content-Length") or "")
        except ValueError:
            raise Refused() from None
        if not 0 < length <= BODY_MAX:
            raise Refused()
        raw = self.rfile.read(length)
        try:
            body = json.loads(raw.decode("utf-8"), object_pairs_hook=_strict_object, parse_constant=_no_constants)
        except (UnicodeDecodeError, ValueError, RecursionError):
            raise Refused() from None
        lobby.sweep()
        return getattr(lobby, route)(body)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, addr, lobby, proxy_hops=0):
        super().__init__(addr, Handler)
        self.lobby = lobby
        self.proxy_hops = proxy_hops

    def handle_error(self, request, client_address):
        # socketserver's default prints a traceback and the client's address to stderr: never.
        log(Ev.HANDLER_ERROR)


def stats_loop(lobby, stop, interval=60):
    while not stop.wait(interval):
        try:
            c = lobby.stats.take()
            if c:
                ads, tokens = lobby.counts()
                log(Ev.STATS, ads_live=ads, tokens_live=tokens, **c)
        except Exception:
            log(Ev.HANDLER_ERROR)


def main():
    port = int(os.environ.get("PORT", "8080"))
    hops = int(os.environ.get("LOBBY_PROXY_HOPS", "0"))
    lobby = Lobby(mojang_has_joined)
    server = Server(("0.0.0.0", port), lobby, proxy_hops=hops)  # compat-ok: a container's server listens everywhere
    stop = threading.Event()
    threading.Thread(target=stats_loop, args=(lobby, stop), daemon=True).start()
    log(Ev.START, port=port)
    try:
        server.serve_forever()
    finally:
        stop.set()


if __name__ == "__main__":
    main()
