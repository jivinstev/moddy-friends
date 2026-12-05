#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Old copies of Moddy Friends keep working with the lobby: a replay of every released copy against this checkout's
lobby (docs/LOBBY_PROTOCOL.md "Old copies keep working", #11). CI runs it on every pull request.

Players update at different times, so the lobby must keep answering every copy that is out there. For each copy (each
released Moddy Friends jar, pre-releases included, and this checkout's mod/ source), the replay starts this checkout's
lobby in-process and drives it with that copy's own lobby code (lobby/compat/OldCopy.java, by reflection: its call
paths, its sign-in server id, its request bodies, and its parsing of the lobby's answers):

  host and friend sign in (challenge, Mojang's joinServer with the copy's server id, session);
  the host advertises (with and without an AutoModpack fingerprint); the friend lists games and the copy reads the
  host's game back field for field; the host withdraws; the friend's list is empty.

A copy that sends something the lobby refuses, or that cannot read what the lobby answers, fails by name and step.

  python3 tools/lobby-compat.py --download DIR [--source]   # CI: every release's jars, plus mod/ compiled
  python3 tools/lobby-compat.py --jars DIR [--source]       # jars already in DIR
  python3 tools/lobby-compat.py --self-test                 # the check bites: a lobby that breaks the format fails it

Needs Java 21+ (java, javac) and the lobby's Python (3.12 in CI). Exit 0 all passed, 1 a copy failed, 2 nothing to run.
"""
import argparse
import base64
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import threading
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
DRIVER = ROOT / "lobby/compat/OldCopy.java"
CORE_SRC = ROOT / "mod/src/main/java/moddyfriends/mod/core"
REPO = "jivinstev/moddy-friends"
TAG_PREFIX = "moddyfriends-"

sys.path.insert(0, str(ROOT / "lobby"))
import lobby as L  # noqa: E402

HOST = ("Host_A", "a" * 31 + "1")
FRIEND = ("Friend_B", "b" * 31 + "2")
ADDRESS = "quiet-otter.ca.e4mc.link"
AMP = "c" * 64


class Mojang:
    """Mojang's session server: joinServer records (name, serverId); hasJoined answers from what was recorded."""

    def __init__(self):
        self.joined = set()
        self.people = dict([HOST, FRIEND])

    def has_joined(self, name, sid):
        if (name, sid) not in self.joined:
            return None
        self.joined.discard((name, sid))
        return self.people[name], name


class Copy:
    """One copy's lobby code, in a JVM of its own."""

    def __init__(self, classpath):
        self.p = subprocess.Popen([java("java"), "-cp", str(classpath), str(DRIVER)], stdin=subprocess.PIPE,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8")

    def ask(self, *fields):
        self.p.stdin.write("\t".join(str(f) for f in fields) + "\n")
        self.p.stdin.flush()
        line = self.p.stdout.readline().rstrip("\n")
        if not line:
            raise Failure("the copy's driver stopped: " + self.p.stderr.read()[-800:].strip())
        kind, _, value = line.partition("\t")
        if kind != "ok":
            raise Failure("the copy's %s: %s" % (fields[0], value))
        if fields[0] == "games" and value != "-":
            return [self.p.stdout.readline().rstrip("\n").split("\t") for _ in range(int(value))]
        return value

    def body(self, *fields):
        return base64.b64decode(self.ask(*fields)).decode("utf-8")

    def close(self):
        try:
            self.p.stdin.close()
            self.p.wait(timeout=20)
        except Exception:
            self.p.kill()


class Failure(Exception):
    pass


def java(tool):
    home = os.environ.get("JAVA_HOME")
    if home and (pathlib.Path(home) / "bin" / tool).exists():
        return str(pathlib.Path(home) / "bin" / tool)
    found = shutil.which(tool)
    if not found:
        raise SystemExit("lobby-compat: %s not found (Java 21+ is needed)" % tool)
    return found


def post(base, path, body):
    req = urllib.request.Request(base + path, data=body.encode("utf-8"), method="POST",
                                 headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, r.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")


def replay(copy, lobby_factory=None):
    """Drive one copy through a fresh lobby. Raises Failure naming the step."""
    mojang = Mojang()
    lob = (lobby_factory or L.Lobby)(mojang.has_joined)
    server = L.Server(("127.0.0.1", 0), lob)
    t = threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True)
    t.start()
    base = "http://127.0.0.1:%d" % server.server_address[1]
    try:
        paths = {c: copy.ask("call", c) for c in ("challenge", "session", "advertise", "withdraw", "games")}

        def call(step, name, body):
            status, answer = post(base, paths[name], body)
            if status != 200:
                raise Failure("%s: the lobby answered %d to the copy's %s %s" % (step, status, paths[name], body))
            return answer

        def sign_in(who):
            name, _ = who
            answer = call("sign-in " + name, "challenge", "{}")     # the body LobbyClient sends
            nonce = copy.ask("nonce", b64(answer))
            if nonce == "-":
                raise Failure("sign-in %s: the copy does not read the challenge's answer %s" % (name, answer))
            mojang.joined.add((name, copy.ask("serverId", nonce)))
            answer = call("sign-in " + name, "session", copy.body("sessionBody", name, nonce))
            token = copy.ask("token", b64(answer))
            if token == "-":
                raise Failure("sign-in %s: the copy does not read the session's answer %s" % (name, answer))
            return token

        host, friend = sign_in(HOST), sign_in(FRIEND)
        for amp in (AMP, None):
            label = "with" if amp else "without"
            call("advertise " + label + " a fingerprint", "advertise",
                 copy.body("advertiseBody", host, ADDRESS, 25565, "1.21.8", amp or "-", FRIEND[1]))
            answer = call("games", "games", copy.body("tokenBody", friend))
            games = copy.ask("games", b64(answer))
            want = [HOST[1], HOST[0], ADDRESS, "25565", "1.21.8", amp or "-"]
            if games == "-" or games != [want]:
                raise Failure("games (%s a fingerprint): the copy read %r from the lobby's %s, wanted [%r]"
                              % (label, games, answer, want))
        call("withdraw", "withdraw", copy.body("tokenBody", host))
        answer = call("games after withdraw", "games", copy.body("tokenBody", friend))
        if copy.ask("games", b64(answer)) != []:
            raise Failure("games after withdraw: the copy did not read an empty list from %s" % answer)
    finally:
        server.shutdown()
        server.server_close()


def b64(s):
    return base64.b64encode(s.encode("utf-8")).decode("ascii")


def api(path):
    req = urllib.request.Request("https://api.github.com/repos/%s/%s" % (REPO, path),
                                 headers={"Accept": "application/vnd.github+json", "User-Agent": "moddy-friends-ci"})
    token = os.environ.get("GITHUB_TOKEN")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read().decode("utf-8"))


def download(dest):
    """Every jar of every Moddy Friends release (pre-releases included: older bundles still pin one), checked against
    the sha256 GitHub lists for it."""
    dest.mkdir(parents=True, exist_ok=True)
    out, page = [], 1
    while True:
        rels = api("releases?per_page=100&page=%d" % page)
        if not rels:
            break
        for rel in rels:
            if rel.get("draft") or not rel["tag_name"].startswith(TAG_PREFIX):
                continue
            for a in rel["assets"]:
                if not a["name"].endswith(".jar"):
                    continue
                path = dest / ("%s__%s" % (rel["tag_name"], a["name"]))
                if not path.exists():
                    with urllib.request.urlopen(a["browser_download_url"], timeout=120) as r:
                        data = r.read()
                    digest = a.get("digest") or ""
                    if digest.startswith("sha256:") and hashlib.sha256(data).hexdigest() != digest[7:]:
                        raise SystemExit("lobby-compat: %s does not match its listed sha256" % a["name"])
                    path.write_bytes(data)
                out.append(path)
        page += 1
    return sorted(out)


def compile_source(dest):
    """This checkout's mod/ lobby code (Minecraft-free), compiled: the copy the next release will ship."""
    dest.mkdir(parents=True, exist_ok=True)
    srcs = sorted(str(p) for p in CORE_SRC.glob("*.java"))
    subprocess.run([java("javac"), "--release", "21", "-d", str(dest)] + srcs, check=True)
    return dest


def run(copies, lobby_factory=None, quiet=False):
    failed = 0
    for label, cp in copies:
        copy = Copy(cp)
        try:
            replay(copy, lobby_factory)
            if not quiet:
                print("PASS  " + label, flush=True)
        except Failure as e:
            failed += 1
            if not quiet:
                print("FAIL  %s: %s" % (label, e), flush=True)
        finally:
            copy.close()
    return failed


def self_test(work):
    """The check must bite: the source copy passes this lobby and fails two lobbies that break the format."""
    copies = [("mod/ source", compile_source(work / "source"))]
    ok = run(copies, quiet=True) == 0

    class RenamedGames(L.Lobby):          # an answer old copies cannot read
        def games(self, body):
            return {"list": super().games(body)["games"]}

    class NewRequiredField(L.Lobby):      # a request old copies do not send
        def advertise(self, body):
            L.fields(body, {"token", "address", "port", "mc", "allow", "region"}, optional={"amp"})
            return super().advertise(body)

    bites = [run(copies, f, quiet=True) == 1 for f in (RenamedGames, NewRequiredField)]
    print("self-test: this lobby %s; a renamed answer field %s; a new required request field %s"
          % ("passes" if ok else "FAILS", "fails" if bites[0] else "PASSES", "fails" if bites[1] else "PASSES"))
    return 0 if ok and all(bites) else 1


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--download", metavar="DIR", help="fetch every Moddy Friends release jar into DIR and replay them")
    ap.add_argument("--jars", metavar="DIR", help="replay the *.jar already in DIR")
    ap.add_argument("--source", action="store_true", help="also replay this checkout's mod/ lobby code")
    ap.add_argument("--self-test", action="store_true", help="prove the check fails a lobby that breaks old copies")
    a = ap.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        work = pathlib.Path(tmp)
        if a.self_test:
            return self_test(work)
        copies = []
        if a.download:
            copies += [(p.name, p) for p in download(pathlib.Path(a.download))]
        if a.jars:
            copies += [(p.name, p) for p in sorted(pathlib.Path(a.jars).glob("*.jar"))]
        if a.source:
            copies.append(("mod/ source", compile_source(work / "source")))
        if not copies:
            print("lobby-compat: no copies to replay (give --download, --jars or --source)")
            return 2
        failed = run(copies)
        print("lobby-compat: %d of %d copies %s" % (len(copies) - failed, len(copies),
                                                   "work with this lobby" if not failed else "work; see FAIL above"))
        return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
