"""The lobby's tests: python3 -m unittest discover -s lobby -v (offline: Mojang is faked).

Every call's happy path, through the reference client over real HTTP; that every refusal is the same bytes and every
answer a whole number of 4 KiB buckets; the time limits; one advertisement per host; that no raw uuid is held; that
nothing in the service can log a uuid, a name, an address, an IP, a token or a nonce; the rate limits.
"""
import ast
import contextlib
import gc
import hashlib
import http.client
import io
import json
import os
import pathlib
import sys
import threading
import unittest

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import client as C  # noqa: E402
import lobby as L   # noqa: E402

A_UUID = "0123456789abcdef0123456789abcdef"
B_UUID = "fedcba9876543210fedcba9876543210"
C_UUID = "00112233445566778899aabbccddeeff"
PEOPLE = {"Alice_A": A_UUID, "Bob_B": B_UUID, "Carol_C": C_UUID}
ADDR = "quiet-fox.e4mc.link"
AMP = "ab" * 32


class Clock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t


class FakeMojang:
    """Mojang's session server: joinServer records (name, serverId); hasJoined answers from what was recorded."""

    def __init__(self):
        self.joined = set()
        self.down = False
        self.lie_name = None

    def join_as(self, name):
        return lambda sid: self.joined.add((name, sid))

    def has_joined(self, name, sid):
        if self.down:
            raise L.MojangError()
        if (name, sid) not in self.joined:
            return None
        self.joined.discard((name, sid))
        return PEOPLE[name], self.lie_name or name


class Base(unittest.TestCase):
    proxy_hops = 0

    def setUp(self):
        self.clock = Clock()
        self.mojang = FakeMojang()
        self.lobby = L.Lobby(self.mojang.has_joined, clock=self.clock)
        self.server = L.Server(("127.0.0.1", 0), self.lobby, proxy_hops=self.proxy_hops)
        self.thread = threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True)
        self.thread.start()
        self.base = "http://127.0.0.1:%d" % self.server.server_address[1]

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def client(self, name):
        c = C.LobbyClient(self.base)
        c.sign_in(name, self.mojang.join_as(name))
        return c

    def raw(self, path, body=None, method="POST", headers=None, data=None):
        """(status, bytes) of one request, for the tests that compare answers byte for byte."""
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_address[1], timeout=10)
        if data is None and body is not None:
            data = json.dumps(body).encode("utf-8")
        h = {"Content-Type": "application/json"}
        h.update(headers or {})
        conn.request(method, path, body=data, headers=h)
        r = conn.getresponse()
        out = r.status, r.read()
        conn.close()
        return out


class ServerHashTest(unittest.TestCase):
    def test_known_values(self):
        # Minecraft's documented examples of its server hash
        self.assertEqual(L.server_hash("Notch"), "4ed1f46bbe04bc756bcb17c0c7ce3e4632f06a48")
        self.assertEqual(L.server_hash("jeb_"), "-7c9d5b0044c130109a5d7b5fb5c317c02b4e28c1")
        self.assertEqual(L.server_hash("simon"), "88e16a1019277b15d58faf0541e11910eb756f6")

    def test_client_and_service_agree(self):
        for i in range(200):
            nonce = hashlib.md5(str(i).encode()).hexdigest()
            self.assertEqual(C.server_id(nonce), L.server_id(nonce))
            self.assertEqual(L.server_id(nonce), L.server_hash("moddy-lobby" + nonce))


class HappyPathTest(Base):
    def test_challenge_session_advertise_games_withdraw(self):
        a, b, c = self.client("Alice_A"), self.client("Bob_B"), self.client("Carol_C")
        for x in (a, b, c):
            self.assertRegex(x.token, r"^[0-9a-f]{64}$")
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID], amp=AMP)
        self.assertEqual(b.games(), [{"host": A_UUID, "name": "Alice_A", "address": ADDR, "port": 25565,
                                      "mc": "1.21.8", "amp": AMP}])
        self.assertEqual(c.games(), [])
        self.assertEqual(a.games(), [])
        a.withdraw()
        self.assertEqual(b.games(), [])

    def test_amp_is_optional_and_several_hosts_list_one_friend(self):
        a, b, c = self.client("Alice_A"), self.client("Bob_B"), self.client("Carol_C")
        a.advertise(ADDR, 1, "26.3", [B_UUID, C_UUID])
        c.advertise("x.y.e4mc.link", 65535, "1.21", [B_UUID])
        games = b.games()
        self.assertEqual([g["name"] for g in games], ["Alice_A", "Carol_C"])
        self.assertIsNone(games[0]["amp"])
        self.assertEqual(games[1]["host"], C_UUID)

    def test_name_is_mojangs_spelling(self):
        self.mojang.lie_name = "alice_a"
        a = self.client("Alice_A")
        self.mojang.lie_name = None
        b = self.client("Bob_B")
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID])
        self.assertEqual(b.games()[0]["name"], "alice_a")

    def test_healthz_reveals_nothing(self):
        a = self.client("Alice_A")
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID])
        status, body = self.raw("/healthz", method="GET")
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(body)["ok"], True)
        self.assertEqual(set(json.loads(body)), {"ok", "pad"})
        self.assertEqual(len(body), 4096)


class UniformityTest(Base):
    def assert_refusal(self, status, body, what):
        self.assertEqual(status, 403, what)
        self.assertEqual(body, L.REFUSAL, what)

    def test_every_refusal_is_the_same_bytes(self):
        self.assertEqual(len(L.REFUSAL), 4096)
        self.assertEqual(json.loads(L.REFUSAL)["error"], "no")
        a = self.client("Alice_A")
        tok = a.token
        good = {"token": tok, "address": ADDR, "port": 25565, "mc": "1.21.8", "allow": [B_UUID]}
        cases = {}

        nonce = json.loads(self.raw("/v1/challenge", {})[1])["nonce"]
        cases["failed hasJoined"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": nonce})
        cases["reused nonce"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": nonce})
        cases["unknown nonce"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": "0" * 32})
        cases["bad nonce"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": "xyz"})
        cases["bad name"] = self.raw("/v1/session", {"name": "Bob B!", "nonce": "0" * 32})
        nonce = json.loads(self.raw("/v1/challenge", {})[1])["nonce"]
        self.mojang.down = True
        self.mojang.join_as("Bob_B")(L.server_id(nonce))
        with contextlib.redirect_stdout(io.StringIO()):
            cases["mojang down"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": nonce})
        self.mojang.down = False
        nonce = json.loads(self.raw("/v1/challenge", {})[1])["nonce"]
        self.mojang.join_as("Bob_B")(L.server_id(nonce))
        self.mojang.lie_name = "Mallory"
        cases["Mojang names someone else"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": nonce})
        self.mojang.lie_name = None
        nonce = json.loads(self.raw("/v1/challenge", {})[1])["nonce"]
        self.clock.t += 61
        self.mojang.join_as("Bob_B")(L.server_id(nonce))
        cases["expired nonce"] = self.raw("/v1/session", {"name": "Bob_B", "nonce": nonce})
        self.clock.t -= 61

        cases["unknown token"] = self.raw("/v1/games", {"token": "1" * 64})
        cases["malformed token"] = self.raw("/v1/games", {"token": "x"})
        cases["no token"] = self.raw("/v1/games", {})
        for k, v in [("address", "evil.example.com"), ("address", "UPPER.e4mc.link"), ("address", ".e4mc.link"),
                     ("address", "a..b.e4mc.link"), ("address", "a" * 64 + ".e4mc.link"), ("port", 0),
                     ("port", 65536), ("port", "25565"), ("port", True), ("port", 25565.0), ("mc", "1.21.8-pre1"),
                     ("mc", "snapshot"), ("mc", 1.21), ("amp", "ab" * 31), ("amp", "AB" * 32), ("allow", []),
                     ("allow", [B_UUID] * 201), ("allow", ["B" * 32]), ("allow", [B_UUID.upper()]),
                     ("allow", "not a list"), ("allow", [42]), ("extra", 1)]:
            cases["advertise %s=%r" % (k, v)[:60]] = self.raw("/v1/advertise", dict(good, **{k: v}))
        cases["missing field"] = self.raw("/v1/advertise", {"token": tok, "address": ADDR})
        cases["not an object"] = self.raw("/v1/games", ["token"])
        cases["not JSON"] = self.raw("/v1/games", data=b"token=1")
        cases["duplicate key"] = self.raw("/v1/games", data=('{"token":"%s","token":"%s"}' % (tok, tok)).encode())
        cases["NaN"] = self.raw("/v1/advertise", data=json.dumps(dict(good, port=float("nan"))).encode())
        cases["wrong content type"] = self.raw("/v1/games", {"token": tok}, headers={"Content-Type": "text/plain"})
        cases["too big"] = self.raw("/v1/games", data=b" " * (L.BODY_MAX + 1))
        cases["empty body"] = self.raw("/v1/games", data=b"")
        cases["identifier in the URL"] = self.raw("/v1/games?token=" + tok, {"token": tok})
        cases["unknown path"] = self.raw("/v1/whois", {"token": tok})
        cases["GET a call"] = self.raw("/v1/games", method="GET")
        self.clock.t += L.TOKEN_TTL + 1
        cases["expired token"] = self.raw("/v1/games", {"token": tok})

        for what, (status, body) in cases.items():
            self.assert_refusal(status, body, what)

    def test_not_advertising_and_not_allowed_look_the_same(self):
        a, b, c = self.client("Alice_A"), self.client("Bob_B"), self.client("Carol_C")
        nobody = self.raw("/v1/games", {"token": c.token})
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID])
        not_listed = self.raw("/v1/games", {"token": c.token})
        a.withdraw()
        withdrawn = self.raw("/v1/games", {"token": c.token})
        a.advertise(ADDR, 25565, "1.21.8", [C_UUID])
        self.clock.t += L.AD_TTL + 1
        expired = self.raw("/v1/games", {"token": c.token})
        self.assertEqual(nobody[0], 200)
        self.assertEqual(json.loads(nobody[1])["games"], [])
        for other in (not_listed, withdrawn, expired):
            self.assertEqual(other, nobody)
        self.assertEqual(len(nobody[1]), 4096)

    def test_answers_are_whole_buckets(self):
        a = self.client("Alice_A")
        for path, body in [("/v1/challenge", {}), ("/v1/games", {"token": a.token}),
                           ("/v1/advertise", {"token": a.token, "address": ADDR, "port": 1, "mc": "1.21.8",
                                              "allow": [B_UUID]}),
                           ("/v1/withdraw", {"token": a.token})]:
            status, raw = self.raw(path, body)
            self.assertEqual(status, 200, path)
            self.assertEqual(len(raw), 4096, path)
        # a big answer grows to the next bucket, never to an exact length
        hosts = []
        limit, L.RATE_PER_IP_SIGNIN = L.RATE_PER_IP_SIGNIN, 1000
        self.addCleanup(setattr, L, "RATE_PER_IP_SIGNIN", limit)
        for i in range(60):
            name = "H%02d" % i
            PEOPLE[name] = hashlib.md5(name.encode()).hexdigest()
            h = self.client(name)
            h.advertise("host-%02d-with-a-long-name.e4mc.link" % i, 25565, "1.21.10", [B_UUID], amp=AMP)
            hosts.append(name)
        b = self.client("Bob_B")
        status, raw = self.raw("/v1/games", {"token": b.token})
        self.assertEqual(len(json.loads(raw)["games"]), 60)
        self.assertGreater(len(raw), 4096)
        self.assertEqual(len(raw) % 4096, 0)
        for name in hosts:
            del PEOPLE[name]

    def test_padding_is_exact_for_every_length(self):
        for n in range(0, 9000, 7):
            out = L.padded({"x": "a" * n})
            self.assertEqual(len(out) % 4096, 0)
            self.assertEqual(json.loads(out)["x"], "a" * n)


class TimeTest(Base):
    def test_nonce_lasts_60_seconds_and_one_use(self):
        c = C.LobbyClient(self.base)
        nonce = c.challenge()
        self.mojang.join_as("Bob_B")(L.server_id(nonce))
        self.clock.t += 59
        c.session("Bob_B", nonce)
        with self.assertRaises(C.Refused):
            c.session("Bob_B", nonce)

    def test_a_nonce_spent_by_a_failure_is_spent(self):
        c = C.LobbyClient(self.base)
        nonce = c.challenge()
        with self.assertRaises(C.Refused):
            c.session("Bob_B", nonce)                    # not joined yet
        self.mojang.join_as("Bob_B")(L.server_id(nonce))
        with self.assertRaises(C.Refused):
            c.session("Bob_B", nonce)

    def test_token_lasts_30_minutes(self):
        b = self.client("Bob_B")
        self.clock.t += L.TOKEN_TTL - 1
        b.games()
        self.clock.t += 2
        with self.assertRaises(C.Refused):
            b.games()

    def test_advertisement_lasts_120_seconds_after_its_last_renewal(self):
        a, b = self.client("Alice_A"), self.client("Bob_B")
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID])
        self.clock.t += 100
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID])     # renewed
        self.clock.t += 100
        self.assertEqual(len(b.games()), 1)
        self.clock.t += 21
        self.assertEqual(b.games(), [])
        self.lobby.sweep()
        self.assertEqual(self.lobby.counts()[0], 0)
        self.assertEqual(self.lobby._invited, {})


class OneAdPerHostTest(Base):
    def test_a_new_advertisement_replaces_the_old(self):
        a, b, c = self.client("Alice_A"), self.client("Bob_B"), self.client("Carol_C")
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID, C_UUID])
        a.advertise("new-one.e4mc.link", 25566, "1.21.8", [B_UUID])
        self.assertEqual([(g["address"], g["port"]) for g in b.games()], [("new-one.e4mc.link", 25566)])
        self.assertEqual(c.games(), [])                  # dropped from the new list: gone at once
        self.assertEqual(self.lobby.counts()[0], 1)

    def test_two_sign_ins_are_one_host(self):
        a1, a2, b = self.client("Alice_A"), self.client("Alice_A"), self.client("Bob_B")
        a1.advertise(ADDR, 1, "1.21.8", [B_UUID])
        a2.advertise("second.e4mc.link", 2, "1.21.8", [B_UUID])
        self.assertEqual([g["address"] for g in b.games()], ["second.e4mc.link"])
        a1.withdraw()
        self.assertEqual(b.games(), [])


def _everything_reachable(root):
    """Every object reachable from root through containers, attributes and slots."""
    seen, stack, out = set(), [root], []
    while stack:
        o = stack.pop()
        if id(o) in seen or callable(o) and not hasattr(o, "__dict__") and not hasattr(o, "__slots__"):
            continue
        seen.add(id(o))
        out.append(o)
        if isinstance(o, dict):
            stack.extend(o.keys())
            stack.extend(o.values())
        elif isinstance(o, (list, tuple, set, frozenset)):
            stack.extend(o)
        elif isinstance(o, (str, bytes, int, float, bool, type(None))):
            pass
        elif isinstance(o, (L.Lobby, L.Ad, L.Stats)):
            if hasattr(o, "__dict__"):
                stack.extend(v for k, v in vars(o).items() if k not in ("_has_joined", "_clock", "_lock"))
            for s in getattr(type(o), "__slots__", ()):
                if hasattr(o, s):
                    stack.append(getattr(o, s))
    return out


class StorageTest(Base):
    def test_no_raw_uuid_or_token_is_held(self):
        a, b = self.client("Alice_A"), self.client("Bob_B")
        a.advertise(ADDR, 25565, "1.21.8", [B_UUID, C_UUID])
        b.advertise("b.e4mc.link", 25565, "1.21.8", [A_UUID])
        b.games()
        secrets_ = [A_UUID, B_UUID, C_UUID, a.token, b.token]
        raw_forms = set()
        for s in secrets_:
            raw_forms |= {s, s.encode(), bytes.fromhex(s)}
        for o in _everything_reachable(self.lobby):
            if isinstance(o, (str, bytes)):
                for s in secrets_:
                    self.assertNotIn(s, o if isinstance(o, str) else o.decode("latin-1"))
                    if isinstance(o, bytes):
                        self.assertNotIn(bytes.fromhex(s), o)
            if isinstance(o, int) and not isinstance(o, bool):
                self.assertNotIn(o, {int(s, 16) for s in secrets_})

    def test_the_sealed_host_uuid_comes_back(self):
        sealed = self.lobby._seal(A_UUID)
        self.assertNotIn(bytes.fromhex(A_UUID), sealed)
        self.assertEqual(self.lobby._unseal(sealed), A_UUID)
        self.assertNotEqual(self.lobby._seal(A_UUID), sealed)        # salted: two seals differ

    def test_two_processes_hash_differently(self):
        other = L.Lobby(self.mojang.has_joined)
        self.assertNotEqual(other._uuid_h(A_UUID), self.lobby._uuid_h(A_UUID))


class RateLimitTest(Base):
    def test_per_token(self):
        b = self.client("Bob_B")
        for _ in range(L.RATE_PER_TOKEN):
            b.games()
        with self.assertRaises(C.Refused):
            b.games()
        self.clock.t += L.RATE_WINDOW                    # a new window forgets the count
        b.games()

    def test_per_address_sign_in(self):
        for _ in range(L.RATE_PER_IP_SIGNIN):
            self.raw("/v1/challenge", {})
        status, body = self.raw("/v1/challenge", {})
        self.assertEqual((status, body), (403, L.REFUSAL))

    def test_rate_counters_hold_no_address_or_token(self):
        b = self.client("Bob_B")
        b.games()
        for o in _everything_reachable(self.lobby._rate):
            if isinstance(o, (bytes, str)):
                self.assertNotIn(b"127.0.0.1", o if isinstance(o, bytes) else o.encode())
                self.assertNotIn(b.token.encode(), o if isinstance(o, bytes) else o.encode())


class ForwardedForTest(Base):
    proxy_hops = 1

    def test_the_front_ends_hop_is_the_one_counted(self):
        # a client cannot dodge the limit by sending its own X-Forwarded-For: the platform appends the real address
        for i in range(L.RATE_PER_IP_SIGNIN):
            self.raw("/v1/challenge", {}, headers={"X-Forwarded-For": "198.51.100.%d, 203.0.113.9" % i})
        status, _ = self.raw("/v1/challenge", {}, headers={"X-Forwarded-For": "203.0.113.9"})
        self.assertEqual(status, 403)
        status, _ = self.raw("/v1/challenge", {}, headers={"X-Forwarded-For": "203.0.113.10"})
        self.assertEqual(status, 200)


# --- logging --------------------------------------------------------------------------------------------------
SOURCE = (HERE / "lobby.py").read_text(encoding="utf-8")
TREE = ast.parse(SOURCE)


def _func(name):
    return next(n for n in ast.walk(TREE) if isinstance(n, ast.FunctionDef) and n.name == name)


class LoggingRuleTest(unittest.TestCase):
    """Nothing in lobby.py writes a line except log(), and log() takes an event and small integers only."""

    def test_no_other_way_to_write_a_line(self):
        log_fn = _func("log")
        inside = {id(n) for n in ast.walk(log_fn)}
        for node in ast.walk(TREE):
            if isinstance(node, (ast.Import, ast.ImportFrom)):
                names = [a.name for a in node.names] + ([node.module] if isinstance(node, ast.ImportFrom) else [])
                for n in names:
                    self.assertNotIn((n or "").split(".")[0], {"logging", "traceback", "warnings", "pprint",
                                                               "faulthandler"}, "imports a logger")
            if isinstance(node, ast.Call) and id(node) not in inside:
                f = node.func
                if isinstance(f, ast.Name):
                    self.assertNotIn(f.id, {"print", "breakpoint", "exec", "eval"}, "line %d" % node.lineno)
                text = ast.unparse(f)
                for bad in ("sys.stdout", "sys.stderr", "sys.__stdout__", "sys.__stderr__", "os.write"):
                    self.assertFalse(text.startswith(bad), "line %d writes with %s" % (node.lineno, text))
            if isinstance(node, ast.Attribute) and id(node) not in inside:
                self.assertNotIn(ast.unparse(node), {"sys.stdout", "sys.stderr"}, "line %d" % node.lineno)

    def test_every_log_call_names_an_event_and_counts(self):
        calls = [n for n in ast.walk(TREE) if isinstance(n, ast.Call) and isinstance(n.func, ast.Name)
                 and n.func.id == "log"]
        self.assertGreater(len(calls), 3)
        for c in calls:
            self.assertEqual(len(c.args), 1, "line %d: log() takes one positional, an Ev" % c.lineno)
            self.assertTrue(isinstance(c.args[0], ast.Attribute) and ast.unparse(c.args[0].value) == "Ev",
                            "line %d" % c.lineno)
            for kw in c.keywords:
                if kw.arg is None:
                    # only the stats loop spreads a dict, and it is Stats.take()'s, whose names are checked below
                    self.assertEqual(ast.unparse(kw.value), "c", "line %d" % c.lineno)
                else:
                    self.assertIn(kw.arg, L.COUNTS, "line %d" % c.lineno)

    def test_stats_counts_are_named_by_literals(self):
        calls = [n for n in ast.walk(TREE) if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute)
                 and n.func.attr == "add" and "stats" in ast.unparse(n.func.value)]
        self.assertGreater(len(calls), 4)
        for c in calls:
            self.assertTrue(isinstance(c.args[0], ast.Constant) and c.args[0].value in L.COUNTS,
                            "line %d" % c.lineno)

    def test_log_refuses_anything_but_counts(self):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            for bad in [lambda: L.log("stats"), lambda: L.log(L.Ev.STATS, calls="3"),
                        lambda: L.log(L.Ev.STATS, calls=int(A_UUID, 16)), lambda: L.log(L.Ev.STATS, uuid=1),
                        lambda: L.log(L.Ev.STATS, calls=-1), lambda: L.log(L.Ev.STATS, calls=1.5),
                        lambda: L.log(L.Ev.STATS, calls=True)]:
                with self.assertRaises((TypeError, ValueError)):
                    bad()
        self.assertEqual(out.getvalue(), "")

    def test_the_library_loggers_are_silenced(self):
        from http.server import BaseHTTPRequestHandler
        from socketserver import BaseServer
        for m in ("log_message", "log_error", "log_request"):
            self.assertIsNot(getattr(L.Handler, m), getattr(BaseHTTPRequestHandler, m), m)
        self.assertIsNot(L.Server.handle_error, BaseServer.handle_error)


class LoggingRunTest(Base):
    """A whole session, with every kind of failure, writes nothing that names anyone."""

    def test_nothing_identifying_reaches_stdout_or_stderr(self):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            a, b = self.client("Alice_A"), self.client("Bob_B")
            a.advertise(ADDR, 25565, "1.21.8", [B_UUID, C_UUID], amp=AMP)
            b.games()
            self.raw("/v1/games", {"token": "1" * 64})
            nonce = C.LobbyClient(self.base).challenge()
            self.mojang.down = True
            self.mojang.join_as("Carol_C")(L.server_id(nonce))
            self.raw("/v1/session", {"name": "Carol_C", "nonce": nonce})
            self.mojang.down = False
            original = self.lobby.games
            self.lobby.games = lambda body: 1 / 0             # a bug inside a handler
            self.raw("/v1/games", {"token": b.token})
            self.lobby.games = original
            self.raw("/v1/games", data=b"\xff\xfe" + b.token.encode())
            stop = threading.Event()
            stop.set()
            c = self.lobby.stats.take()
            ads, tokens = self.lobby.counts()
            L.log(L.Ev.STATS, ads_live=ads, tokens_live=tokens, **c)
        text = out.getvalue() + err.getvalue()
        self.assertIn('"event": "mojang_error"', text)
        self.assertIn('"event": "handler_error"', text)
        self.assertIn('"event": "stats"', text)
        for secret in [A_UUID, B_UUID, C_UUID, "Alice_A", "Bob_B", "Carol_C", ADDR, AMP, "127.0.0.1", a.token,
                       b.token, nonce, L.server_id(nonce)]:
            self.assertNotIn(secret, text)
        for line in text.splitlines():
            rec = json.loads(line)
            for k, v in rec.items():
                if k not in ("severity", "event"):
                    self.assertIsInstance(v, int, line)


class MojangAddressTest(unittest.TestCase):
    """Mojang's hasJoined by default; LOBBY_MOJANG_HAS_JOINED (the end-to-end test's session stand-in) replaces it."""

    def where(self, env):
        import subprocess
        code = "import lobby; print(lobby.MOJANG_HAS_JOINED)"
        e = {k: v for k, v in os.environ.items() if k != "LOBBY_MOJANG_HAS_JOINED"}
        e.update(env)
        r = subprocess.run([sys.executable, "-c", code], cwd=str(HERE), env=e, capture_output=True, text=True,
                           encoding="utf-8", check=True)
        return r.stdout.strip()

    def test_default_is_mojang(self):
        self.assertEqual(self.where({}), "https://sessionserver.mojang.com/session/minecraft/hasJoined")

    def test_override(self):
        url = "http://127.0.0.1:8765/session/minecraft/hasJoined"
        self.assertEqual(self.where({"LOBBY_MOJANG_HAS_JOINED": url}), url)


if __name__ == "__main__":
    unittest.main()
