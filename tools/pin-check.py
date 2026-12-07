#!/usr/bin/env python3
"""The pin check (F26): the fast integration test for a bundle that only moves Moddy, Moddy Worlds or NeoForge pins.

    python3 tools/pin-check.py plan --bundle ID [--base ID]
    python3 tools/pin-check.py run --bundle ID --mc VERSION --jar java/build/moddy-friends.jar --work DIR [--java JAVA]

`plan` compares bundle ID with the bundle before it (or --base: from bundles/, else from the `bundles` release, where
the follow workflow publishes without committing) and prints one JSON line:
  {"bundle", "base", "kind", "versions", "why"}
  kind "pins"  -- only Moddy, Moddy Worlds, NeoForge or Just Moddy pins moved: `run` each of `versions` (minutes, on
                  GitHub's runners, no account);
  kind "e2e"   -- Moddy Friends or a multiplayer mod (e4all, Simple Voice Chat, AutoModpack) moved, or a version was
                  added: that is a change to how friends connect, and it is checked by the end-to-end test
                  (.github/workflows/e2e.yml, tier 1), not by this one;
  kind "none"  -- nothing a player installs moved.

`run` checks one Minecraft version of the bundle the way a host gets it, with no game client:
  1. the installer's own `host --new-game --mc VERSION --worlds <the Worlds the bundle pins> --bundle ID` (read from the
     checkout's bundles/, `--bundle-dir`: a bundle is checked before it is published, F27): every
     download, its hash, NeoForge's install, the configs, the invitation (the host's name check answered by a stand-in
     on 127.0.0.1, as in the end-to-end test; no account, no network sign-in);
  2. NeoForge's own server for that version, with the mods the installer put in the host's game, except the ones that
     only run inside a player's own game (CLIENT_ONLY: e4all, whose relay is a client's; no pin bump moves it);
  3. the server must start ("Done (") and stop cleanly, with no mod-loading error, and NeoForge must have started every
     mod each of those jars declares.
It proves the pinned jars load together on that Minecraft and NeoForge, and that the installer installs them. It does
not join a game (the end-to-end test does). Exit 0 pass, 1 fail, 2 usage.
"""
import argparse
import http.server
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from moddy_friends import bundle as B  # noqa: E402

NEO_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge/{v}/neoforge-{v}-installer.jar"
HOST_NAME = "PinCheck"
HOST_UUID = "00000000000000000000000000000f26"
CONNECT_KEYS = ("mods",)            # moving any of these is a change to how friends connect: the end-to-end test's
PIN_KEYS = ("moddy", "worlds", "neoforge", "neoforge_from")
# mods that run only inside a player's game (e4all hooks the integrated server's LAN opening and loads client classes
# on a dedicated server): the server boot leaves them out
CLIENT_ONLY = ("e4all-",)
BAD_LINES = re.compile(r"Mod loading has failed|Failed to load datapacks|Failed to (?:load|start) the minecraft server|Encountered an unexpected "
                       r"exception|Exception in server tick loop|This crash report has been saved|Missing or unsupported "
                       r"mandatory dependencies|ModLoadingException|Incompatible mods found")


# The world has been saved: the last thing a "stop" does that the check needs. A JVM that then aborts (exit -6, a
# native crash in its shutdown, #54) has still loaded the bundle and saved the world, which is what this check proves.
SAVED = re.compile(r"All dimensions are saved|All chunks are saved")


def shutdown_verdict(code, lines):
    """What the server's exit code means once it reached Done and was told to stop: (problem, warning)."""
    if code in (0, None):
        return None, None
    if any(SAVED.search(s) for s in lines):
        return None, f"the server saved the world and then exited {code} while shutting down (#54): not a failure"
    return f"the server stopped with exit {code}", None


def log(*a):
    print("pin-check:", *a, flush=True)


# ── plan ────────────────────────────────────────────────────────────────────────────────────────────────────────────

def plan(new, base):
    """{"kind", "versions", "why"} for moving from bundle `base` (None: no bundle before) to `new`."""
    if base is None:
        return {"kind": "e2e", "versions": [], "why": ["no bundle before this one"]}
    why, versions, connect = [], [], False
    if new.get("mods") != base.get("mods"):
        connect = True
        why.append("the multiplayer mods' or Moddy Friends' entry changed (mods)")
    nv, bv = new.get("versions") or {}, base.get("versions") or {}
    for mc in sorted(set(nv) | set(bv), key=B.invite.mc_key):
        if mc not in bv:
            connect = True
            why.append(f"{mc} is new to Play with friends")
            continue
        if mc not in nv:
            why.append(f"{mc} is no longer offered")
            continue
        a, b = nv[mc], bv[mc]
        for k in CONNECT_KEYS:
            if a.get(k) != b.get(k):
                connect = True
                why.append(f"{mc}: {k} moved")
        moved = [k for k in PIN_KEYS if a.get(k) != b.get(k)]
        if moved:
            versions.append(mc)
            why.append(f"{mc}: {', '.join(moved)} moved")
    ns, bs = new.get("solo") or {}, base.get("solo") or {}
    for mc in sorted(set(ns) | set(bs), key=B.invite.mc_key):
        if ns.get(mc) != bs.get(mc) and mc not in versions and mc in nv:
            versions.append(mc)
            why.append(f"{mc}: Just Moddy moved")
        elif ns.get(mc) != bs.get(mc) and mc not in nv:
            why.append(f"{mc}: Just Moddy moved (no Play with friends there: the installer's tests cover it)")
    if connect:
        return {"kind": "e2e", "versions": sorted(versions, key=B.invite.mc_key), "why": why}
    return {"kind": "pins" if versions else "none", "versions": sorted(versions, key=B.invite.mc_key), "why": why}


def released(bid):
    """Bundle `bid` as bundle-<bid>.json on the `bundles` release: the follow workflow publishes there and never
    commits, so the bundle players have can be missing from bundles/ (F27)."""
    req = urllib.request.Request(B.DOWNLOADS + f"bundle-{bid}.json", headers={"User-Agent": "moddy-friends-pin-check"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return B.parse(r.read().decode("utf-8"), bid)


def previous_id(bid, store):
    older = sorted((i for i in B.local_ids(store) if B.id_key(i) < B.id_key(bid)), key=B.id_key)
    return older[-1] if older else None


# ── run ─────────────────────────────────────────────────────────────────────────────────────────────────────────────

class _Standin(http.server.BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802
        name = self.path.rsplit("/", 1)[-1]
        if self.path.startswith("/users/profiles/minecraft/") and name == HOST_NAME:
            body = json.dumps({"id": HOST_UUID, "name": HOST_NAME}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(404)
            self.end_headers()

    def log_message(self, *a):
        pass


def standin():
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Standin)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv, f"http://127.0.0.1:{srv.server_address[1]}"


def download(url, dest):
    req = urllib.request.Request(url, headers={"User-Agent": "moddy-friends-pin-check"})
    with urllib.request.urlopen(req, timeout=120) as r, open(dest, "wb") as f:
        shutil.copyfileobj(r, f)


def worlds_for(b, mc):
    out = []
    for w in ("isle", "arena"):
        e = ((b["versions"].get(mc) or {}).get("worlds") or {}).get(w) or {}
        if e.get("release") or e.get("unknown"):
            out.append(w)
    return out


def install_host(java, jar, bid, mc, worlds, work):
    mcdir = work / "minecraft"
    mcdir.mkdir(parents=True, exist_ok=True)
    (mcdir / "launcher_profiles.json").write_text('{"profiles": {}, "settings": {}, "version": 3}\n', encoding="utf-8")
    srv, base = standin()
    try:
        cmd = [java, "-jar", str(jar), "host", "--new-game", "--mc", mc, "--bundle", bid, "--name", HOST_NAME,
               "--minecraft-dir", str(mcdir), "--yes", "--mojang-standin", base,
               "--bundle-dir", str(ROOT / "bundles")]     # the checkout's bundles: the one checked is not published yet
        if worlds:
            cmd[cmd.index("--bundle"):cmd.index("--bundle")] = ["--worlds", ",".join(worlds)]
        t = time.time()
        r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    finally:
        srv.shutdown()
    out = (r.stdout or "") + (r.stderr or "")
    (work / "installer.log").write_text(out, encoding="utf-8")
    if r.returncode != 0:
        return None, f"the installer's host exited {r.returncode}: " + " | ".join(out.strip().splitlines()[-3:])
    inst = mcdir / "instances" / f"moddy-host-{mc}"
    if not (inst / "mods").is_dir():
        return None, f"the installer reported success but made no {inst}/mods"
    log(f"{mc}: installer host: exit 0, {time.time() - t:.0f} s, worlds {worlds or 'none'}")
    return inst, None


def mod_ids(jar):
    """The mod ids a jar declares (META-INF/neoforge.mods.toml)."""
    try:
        with zipfile.ZipFile(jar) as z:
            toml = z.read("META-INF/neoforge.mods.toml").decode("utf-8", "replace")
    except (KeyError, OSError, zipfile.BadZipFile):
        return []
    ids, table = set(), None
    for line in toml.splitlines():
        s = line.strip()
        if s.startswith("["):
            table = s
        m = re.match(r'modId\s*=\s*"([^"]+)"', s)
        if m and table == "[[mods]]":                   # not a [[dependencies.x]] entry's modId
            ids.add(m.group(1))
    return sorted(ids)


def boot_server(java, neo, mods_dir, work, timeout):
    sdir = work / "server"
    sdir.mkdir(parents=True, exist_ok=True)
    inst_jar = work / f"neoforge-{neo}-installer.jar"
    t = time.time()
    download(NEO_MAVEN.format(v=neo), inst_jar)
    r = subprocess.run([java, "-jar", str(inst_jar), "--install-server", str(sdir)], capture_output=True, text=True,
                       encoding="utf-8", errors="replace", cwd=str(work))
    (work / "neoforge-install.log").write_text((r.stdout or "") + (r.stderr or ""), encoding="utf-8")
    if r.returncode != 0:
        return f"NeoForge {neo}'s server install exited {r.returncode}"
    args = sdir / "libraries" / "net" / "neoforged" / "neoforge" / neo / ("win_args.txt" if os.name == "nt" else "unix_args.txt")
    if not args.is_file():
        return f"NeoForge {neo}'s server install made no {args.name}"
    log(f"NeoForge {neo} server installed, {time.time() - t:.0f} s")
    (sdir / "mods").mkdir(exist_ok=True)
    jars = sorted(p.name for p in mods_dir.iterdir() if p.suffix == ".jar" and not p.name.startswith(CLIENT_ONLY))
    for n in jars:
        shutil.copy2(mods_dir / n, sdir / "mods" / n)
    (sdir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    (sdir / "server.properties").write_text("view-distance=4\nsimulation-distance=4\nspawn-protection=0\n"
                                            "level-seed=26\nmotd=pin-check\nserver-port=0\n", encoding="utf-8")
    t = time.time()
    home = work / "home"                    # Moddy writes its own files under the user's home: keep them in the work dir
    home.mkdir(exist_ok=True)
    p = subprocess.Popen([java, "-Xmx3G", f"-Duser.home={home}", f"@{args.relative_to(sdir).as_posix()}", "nogui"], cwd=str(sdir),
                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                         encoding="utf-8", errors="replace")
    lines, done, bad = [], False, []

    def read():
        for line in p.stdout:
            lines.append(line)
    th = threading.Thread(target=read, daemon=True)
    th.start()
    while time.time() - t < timeout and p.poll() is None:
        if not done and any(BAD_LINES.search(s) for s in lines):
            time.sleep(3)
            break
        if not done and any("Done (" in s for s in lines):
            done = True
            log(f"server: Done, {time.time() - t:.0f} s; stopping")
            p.stdin.write("stop\n")
            p.stdin.flush()
        time.sleep(1)
    if p.poll() is None:
        p.kill()
    p.wait()
    th.join(5)
    (work / "server.log").write_text("".join(lines), encoding="utf-8")
    bad = [s.strip() for s in lines if BAD_LINES.search(s)]
    if not done:
        tail = " | ".join(s.strip() for s in lines[-4:])
        return f"the server did not start in {timeout} s (exit {p.returncode}): {tail}"
    if bad:
        return "the server logged: " + " | ".join(bad[:3])
    for crash in sorted(sdir.glob("hs_err_pid*.log")):    # a JVM crash file goes up with the logs
        shutil.copy2(crash, work / crash.name)
    problem, warning = shutdown_verdict(p.returncode, lines)
    if problem:
        return problem
    if warning:
        log(f"::warning::{warning}")
    debug = sdir / "logs" / "debug.log"
    text = debug.read_text(encoding="utf-8", errors="replace") if debug.is_file() else "".join(lines)
    missing = []
    for n in jars:
        ids = mod_ids(sdir / "mods" / n)
        if not ids or not all(f"eventbus for {i}" in text for i in ids):
            missing.append(f"{n} ({', '.join(ids) or 'no mod id'})")
    if missing:
        return "NeoForge never started these mods: " + ", ".join(missing)
    log(f"server: started and stopped cleanly with {len(jars)} mods: {', '.join(jars)}")
    return None


def run(a):
    b = B.load_local(a.bundle, ROOT / "bundles")
    if b is None:
        log(f"no bundle {a.bundle} in bundles/")
        return 2
    if not B.friends_supports(b, a.mc):
        log(f"bundle {a.bundle} does not offer Play with friends on {a.mc}")
        return 1
    work = pathlib.Path(a.work).resolve()
    if work.exists():
        shutil.rmtree(work)
    work.mkdir(parents=True)
    worlds = worlds_for(b, a.mc)
    inst, err = install_host(a.java, pathlib.Path(a.jar).resolve(), a.bundle, a.mc, worlds, work)
    if err:
        log(f"FAIL {a.mc}: {err}")
        return 1
    err = boot_server(a.java, (b["versions"][a.mc])["neoforge"], inst / "mods", work, a.timeout)
    if err:
        log(f"FAIL {a.mc}: {err}")
        return 1
    log(f"PASS {a.mc}: bundle {a.bundle} installs and its mods load together")
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("plan")
    p.add_argument("--bundle", required=True)
    p.add_argument("--base")
    r = sub.add_parser("run")
    r.add_argument("--bundle", required=True)
    r.add_argument("--mc", required=True)
    r.add_argument("--jar", required=True)
    r.add_argument("--work", required=True)
    r.add_argument("--java", default="java")
    r.add_argument("--timeout", type=int, default=600)
    a = ap.parse_args(argv)
    if a.cmd == "plan":
        store = ROOT / "bundles"
        new = B.load_local(a.bundle, store)
        if new is None:
            print(f"pin-check: no bundle {a.bundle} in bundles/", file=sys.stderr)
            return 2
        bid = a.base or previous_id(a.bundle, store)
        base = B.load_local(bid, store) if bid else None
        if bid and base is None:                 # published by the follow workflow, never committed (F27)
            base = released(bid)
        out = {"bundle": a.bundle, "base": bid, **plan(new, base)}
        print(json.dumps(out, sort_keys=True))
        return 0
    return run(a)


if __name__ == "__main__":
    sys.exit(main())
