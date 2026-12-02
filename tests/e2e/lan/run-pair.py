#!/usr/bin/env python3
"""Run a LAN pair: a HOST client that opens a world to LAN (driven by a playtest script through the Gate C carrier)
and a GUEST client that joins it (--quickPlayMultiplayer), each on its own Xvfb display, the guest in its own network
namespace (see lan-net.sh). Collects both logs and screenshots of the guest.

    python3 run-pair.py --case NAME --host-mods A.jar,B.jar --guest-mods C.jar [--guest-vanilla]
                        --host-script host.playtest [--hold 60] [--shots 5,20,40] [--extra-host DIR] [--extra-guest DIR]
                        [--keep-guest] [--keep-host] [--on-joined CMD] [--guest-only] [--guest-timeout 240]

Paths (environment):
  LAN_E2E_HOME   where the Minecraft files and instances live (default ~/lan-e2e); must hold a real-install.py install
                 of 1.21.8 + NeoForge 21.8.57 (see README.md, "Setup")
  LAN_E2E_OUT    where evidence goes (default $LAN_E2E_HOME/out)
  MMVU_DIR       a checkout of mc-mod-version-upgrade (default: ../mc-mod-version-upgrade beside this repository);
                 its tools/real-install.py builds the launch command (imported, not copied)
  LAN_NETNS / LAN_HOST_IP   the guest's namespace and the host's LAN address (lan-net.sh's defaults)

The host's mods always include the Gate C carrier (gatec-carrier-1.21.8.jar in the jars folder). Every jar named is
looked up in $LAN_E2E_HOME/jars. Run it under `flock /tmp/mc-client.lock` when other clients share the machine.
Standard library only; Linux only (namespaces, Xvfb).
"""
import argparse, importlib.util, json, os, pathlib, re, shutil, signal, subprocess, sys, time

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parents[2]
HOME = pathlib.Path(os.environ.get("LAN_E2E_HOME", pathlib.Path.home() / "lan-e2e"))
OUT = pathlib.Path(os.environ.get("LAN_E2E_OUT", HOME / "out"))
MMVU = pathlib.Path(os.environ.get("MMVU_DIR", REPO.parent / "mc-mod-version-upgrade"))
NETNS = os.environ.get("LAN_NETNS", "mclan-guest")
HOST_IP = os.environ.get("LAN_HOST_IP", "10.99.0.1")
MC, NEO = "1.21.8", "neoforge-21.8.57"
CARRIER = "gatec-carrier-1.21.8.jar"


def _ri():
    spec = importlib.util.spec_from_file_location("real_install", MMVU / "tools" / "real-install.py")
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def make_instance(path, mods, extra=None, keep=False):
    path = pathlib.Path(path)
    if path.exists() and not keep:
        shutil.rmtree(path)
    (path / "mods").mkdir(parents=True, exist_ok=True)
    for old in (path / "mods").glob("*.jar"):
        old.unlink()
    for m in mods:
        src = HOME / "jars" / m
        if not src.is_file():
            sys.exit(f"missing jar {src}")
        shutil.copyfile(src, path / "mods" / m)
    opts = path / "options.txt"
    if not opts.exists():
        opts.write_text("onboardAccessibility:false\npauseOnLostFocus:false\nnarrator:0\ntutorialStep:none\n"
                        "skipMultiplayerWarning:true\njoinedFirstServer:true\nsoundCategory_master:1.0\n",
                        encoding="utf-8")
    if extra:
        shutil.copytree(extra, path, dirs_exist_ok=True)
    return path


def xvfb(display):
    lock = pathlib.Path(f"/tmp/.X{display}-lock")
    if lock.exists():
        try:
            os.kill(int(lock.read_text().strip()), 0)
            return None                       # already running
        except Exception:
            lock.unlink()
    p = subprocess.Popen(["Xvfb", f":{display}", "-screen", "0", "1280x720x24", "-nolisten", "tcp"],
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
    time.sleep(1.5)
    return p


def shot(display, dest):
    dest.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["import", "-display", f":{display}", "-window", "root", str(dest)],
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def guest_input(kind, arg, display=72):
    env = dict(os.environ, DISPLAY=f":{display}")
    if kind == "click":
        x, y = arg.split(",")
        cmd = ["xdotool", "mousemove", x, y, "sleep", "0.3", "click", "1"]
    elif kind == "key":
        cmd = ["xdotool", "key", arg]
    else:
        raise SystemExit(f"unknown guest action {kind}")
    subprocess.run(cmd, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def read(p):
    try:
        return pathlib.Path(p).read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def wait_for(paths, pattern, timeout, proc=None):
    rx, t0 = re.compile(pattern), time.time()
    while time.time() - t0 < timeout:
        for p in paths:
            m = rx.search(read(p))
            if m:
                return m
        if proc is not None and proc.poll() is not None:
            return None
        time.sleep(1)
    return None


def stop(proc):
    if proc is None or proc.poll() is not None:
        return
    try:
        os.killpg(proc.pid, signal.SIGTERM)
        proc.wait(20)
    except Exception:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except Exception:
            pass


def launch(ri, plat, vid, inst, user, display, outdir, props=None, netns=None, extra_args=(), env_extra=None,
           egress=False):
    argv, missing = ri.build_launch(HOME / "minecraft", vid, inst, plat, props=props, xmx="3G", username=user)
    if missing:
        sys.exit(f"missing libraries: {missing[:3]}")
    argv += list(extra_args)
    env = dict(os.environ, DISPLAY=f":{display}", LIBGL_ALWAYS_SOFTWARE="1")
    env.update(env_extra or {})
    if netns:
        # the guest's namespace cannot reach the loopback proxy: no proxy settings, unless egress-bridge.py carries
        # them to the host's LAN address
        jto = env.pop("JAVA_TOOL_OPTIONS", None)
        if egress and jto:
            env["JAVA_TOOL_OPTIONS"] = jto.replace("proxyHost=127.0.0.1", f"proxyHost={HOST_IP}")
            for k in ("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy"):
                if env.get(k):
                    env[k] = env[k].replace("127.0.0.1", HOST_IP)
        else:
            for k in ("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy"):
                env.pop(k, None)
        argv = ["ip", "netns", "exec", netns] + argv
    outdir.mkdir(parents=True, exist_ok=True)
    (outdir / "command.txt").write_text(" ".join(argv), encoding="utf-8")
    (inst / "natives").mkdir(exist_ok=True)
    so, se = open(outdir / "stdout.log", "wb"), open(outdir / "stderr.log", "wb")
    return subprocess.Popen(argv, cwd=str(inst), stdout=so, stderr=se, env=env, start_new_session=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--case", required=True)
    ap.add_argument("--host-mods", default="")
    ap.add_argument("--guest-mods", default="")
    ap.add_argument("--guest-vanilla", action="store_true", help="the guest runs vanilla 1.21.8 (no NeoForge)")
    ap.add_argument("--host-script", required=True)
    ap.add_argument("--hold", type=int, default=60, help="seconds the pair stays up after the guest joined")
    ap.add_argument("--shots", default="5,20,40", help="seconds after the join to screenshot the guest")
    ap.add_argument("--extra-host"); ap.add_argument("--extra-guest")
    ap.add_argument("--keep-host", action="store_true"); ap.add_argument("--keep-guest", action="store_true")
    ap.add_argument("--on-joined", help="shell command run once the guest has joined (env: CASE_OUT)")
    ap.add_argument("--guest-actions", default="",
                    help="inputs to the guest's window, SECONDS:click:X,Y or SECONDS:key:NAME separated by ';' "
                         "(seconds after the join; xdotool on the guest's Xvfb display, 1280x720)")
    ap.add_argument("--guest-timeout", type=int, default=300)
    ap.add_argument("--host-env", default="", help="KEY=VAL,KEY=VAL for the host's game")
    ap.add_argument("--guest-env", default="", help="KEY=VAL,KEY=VAL for the guest's game")
    ap.add_argument("--host-name", default="Host"); ap.add_argument("--guest-name", default="Guest")
    ap.add_argument("--guest-egress", action="store_true",
                    help="the guest reaches the internet through the machine's proxy (egress-bridge.py)")
    ap.add_argument("--timeline", default=None,
                    help="instead of one guest join: actions at seconds after the host opened to LAN, "
                         "SEC:KIND[:ARG] separated by ';'. KIND: guest-launch, guest-stop, click (X,Y), key (NAME), "
                         "type (TEXT into chat), host-click, host-key, host-type (the same on the host's window), "
                         "shot (NAME), shell (CMD, env CASE_OUT, HOST_DIR, GUEST_DIR), end. While it runs, a line "
                         "written to <out>/control (the same KIND:ARG) is done at once.")
    ap.add_argument("--shot-every", type=int, default=0, help="timeline mode: screenshot the guest every N s")
    ap.add_argument("--no-guest-netns", action="store_true", help="run the guest in the root namespace (127.0.0.1)")
    a = ap.parse_args()

    ri = _ri()
    plat = ri.Plat.host()
    out = OUT / a.case
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)
    kv = lambda s: dict(x.split("=", 1) for x in s.split(",") if x)
    host_inst = make_instance(HOME / "run" / a.case / "host", [CARRIER] + [m for m in a.host_mods.split(",") if m],
                              a.extra_host, a.keep_host)
    guest_inst = make_instance(HOME / "run" / a.case / "guest", [m for m in a.guest_mods.split(",") if m],
                               a.extra_guest, a.keep_guest)
    script = pathlib.Path(a.host_script).resolve()
    hx, gx = xvfb(71), xvfb(72)
    res = {"case": a.case, "host_mods": a.host_mods, "guest_mods": a.guest_mods,
           "guest_vanilla": a.guest_vanilla, "host_ip": HOST_IP}
    host = guest = None
    sess_url = f"http://{HOST_IP}:8765"
    auth = {"minecraft.api.session.host": sess_url, "minecraft.api.services.host": sess_url}
    sess = subprocess.Popen([sys.executable, str(HERE / "fake-session.py"), "--bind", HOST_IP],
                            stdout=open(out / "fake-session.log", "wb"), stderr=subprocess.STDOUT,
                            start_new_session=True)
    bridge = None
    if a.guest_egress:
        bridge = subprocess.Popen([sys.executable, str(HERE / "egress-bridge.py"), "--listen", HOST_IP],
                                  stdout=open(out / "egress-bridge.log", "wb"), stderr=subprocess.STDOUT,
                                  start_new_session=True)
    try:
        props = dict(auth, **{"smokeharness.boottest": "true", "smokeharness.testmode": "playtest",
                 "smokeharness.playtest": str(script), "smokeharness.playtest.out": str(out / "host-playtest"),
                 "smokeharness.namespaces": "minecraft"})
        host = launch(ri, plat, NEO, host_inst, a.host_name, 71, out / "host", props=props, env_extra=kv(a.host_env))
        hlog = [host_inst / "logs" / "latest.log", out / "host" / "stdout.log"]
        m = wait_for(hlog, r"Started serving on (\d+)|SMOKEHARNESS_BOOT_TEST: (PASS|FAIL)", 420, host)
        res["host_published"] = bool(m and m.group(1))
        if not res["host_published"]:
            res["error"] = "the host never opened its world to LAN"
            return res
        addr = HOST_IP if not a.no_guest_netns else "127.0.0.1"
        if a.timeline is not None:
            return run_timeline(a, ri, plat, guest_inst, out, res, host, auth, kv, addr)
        guest = launch(ri, plat, MC if a.guest_vanilla else NEO, guest_inst, a.guest_name, 72, out / "guest",
                       props=auth, netns=None if a.no_guest_netns else NETNS,
                       extra_args=["--quickPlayMultiplayer", f"{addr}:25565"], env_extra=kv(a.guest_env),
                       egress=a.guest_egress)
        glog = [guest_inst / "logs" / "latest.log", out / "guest" / "stdout.log"]
        joined = wait_for(hlog, re.escape(a.guest_name) + r" joined the game", a.guest_timeout, guest)
        res["guest_joined"] = bool(joined)
        if not joined:
            shot(72, out / "shots" / "guest-no-join.png")
            res["error"] = "the guest never joined"
            return res
        t0 = time.time()
        if a.on_joined:
            subprocess.Popen(a.on_joined, shell=True, env=dict(os.environ, CASE_OUT=str(out)))
        timeline = [(int(x), "shot", "") for x in a.shots.split(",") if x]
        for act in (x for x in a.guest_actions.split(";") if x.strip()):
            sec, kind, arg = act.strip().split(":", 2)
            timeline.append((int(sec), kind, arg))
        for sec, kind, arg in sorted(timeline):
            while time.time() - t0 < sec:
                time.sleep(0.5)
            if kind == "shot":
                shot(72, out / "shots" / f"guest-{sec:03d}s.png")
                shot(71, out / "shots" / f"host-{sec:03d}s.png")
            else:
                guest_input(kind, arg)
                res.setdefault("guest_inputs", []).append(f"{sec}s {kind} {arg}")
        while time.time() - t0 < a.hold and host.poll() is None:
            time.sleep(1)
    finally:
        stop(guest)
        stop(host)
        for p in (hx, gx, sess, bridge):
            stop(p)
        for inst, role in ((host_inst, "host"), (guest_inst, "guest")):
            (out / role).mkdir(parents=True, exist_ok=True)      # timeline mode has guest-N folders, not guest/
            if (inst / "logs" / "latest.log").is_file():
                shutil.copyfile(inst / "logs" / "latest.log", out / role / "latest.log")
            for c in (inst / "crash-reports").glob("*") if (inst / "crash-reports").is_dir() else ():
                shutil.copyfile(c, out / role / c.name)
        res.update(summarize(out))
        (out / "result.json").write_text(json.dumps(res, indent=2), encoding="utf-8")
        print(json.dumps(res, indent=2))
    return res


def run_timeline(a, ri, plat, guest_inst, out, res, host, auth, kv, addr):
    """The timeline mode: the guest is launched, stopped and driven by the script of actions (and the control file)."""
    state = {"guest": None, "n": 0}
    acts = []
    for item in (x.strip() for x in a.timeline.split(";") if x.strip()):
        sec, _, rest = item.partition(":")
        kind, _, arg = rest.partition(":")
        acts.append((int(sec), kind, arg))
    acts.sort(key=lambda t: t[0])
    log = res.setdefault("timeline", [])
    env = dict(os.environ, CASE_OUT=str(out), HOST_DIR=str(HOME / "run" / a.case / "host"), GUEST_DIR=str(guest_inst))

    def do(kind, arg, t):
        log.append(f"{t:5.0f}s {kind} {arg}".rstrip())
        if kind == "guest-launch":
            if state["guest"] is not None:
                stop(state["guest"])
            state["n"] += 1
            state["guest"] = launch(ri, plat, MC if a.guest_vanilla else NEO, guest_inst, a.guest_name, 72,
                                    out / f"guest-{state['n']}", props=auth,
                                    netns=None if a.no_guest_netns else NETNS,
                                    extra_args=["--quickPlayMultiplayer", f"{addr}:25565"],
                                    env_extra=kv(a.guest_env), egress=a.guest_egress)
        elif kind == "guest-stop":
            stop(state["guest"]); state["guest"] = None
        elif kind in ("click", "key"):
            guest_input(kind, arg)
        elif kind in ("host-click", "host-key"):
            guest_input(kind[5:], arg, display=71)
        elif kind in ("type", "host-type"):      # open chat (t), type the text, press Enter
            d = 71 if kind == "host-type" else 72
            guest_input("key", "t", display=d); time.sleep(1.0)
            subprocess.run(["xdotool", "type", "--delay", "40", arg], env=dict(os.environ, DISPLAY=f":{d}"))
            time.sleep(0.5); guest_input("key", "Return", display=d)
        elif kind == "shot":
            shot(72, out / "shots" / f"{t:04.0f}s-guest-{arg or 'x'}.png")
            shot(71, out / "shots" / f"{t:04.0f}s-host-{arg or 'x'}.png")
        elif kind == "shell":
            r = subprocess.run(arg, shell=True, env=env, capture_output=True, text=True, encoding="utf-8")
            log.append("      -> " + (r.stdout + r.stderr).strip().replace("\n", " | ")[:400])
        return kind != "end"

    t0, i, last_shot, ctl = time.time(), 0, 0, out / "control"
    ctl.write_text("", encoding="utf-8")
    done = 0
    while host.poll() is None:
        t = time.time() - t0
        while i < len(acts) and acts[i][0] <= t:
            if not do(acts[i][1], acts[i][2], t):
                host_alive = False
                i = len(acts) + 1
                break
            i += 1
        if i > len(acts):
            break
        lines = read(ctl).splitlines()
        for line in lines[done:]:
            k, _, arg = line.strip().partition(":")
            if k and not do(k, arg, t):
                i = len(acts) + 1
        done = len(lines)
        if i > len(acts):
            break
        if a.shot_every and t - last_shot >= a.shot_every:
            last_shot = t
            shot(72, out / "shots" / f"{t:04.0f}s-guest.png")
        if t > a.hold:
            break
        time.sleep(0.5)
    stop(state["guest"])
    if (guest_inst / "logs").is_dir():
        shutil.copytree(guest_inst / "logs", out / "guest-logs", dirs_exist_ok=True)
    return res


PATTERNS = {
    "host": {
        "pack_published": r"item pack published at (\S+)",
        "pack_moved": r"item pack moved from (\S+) to (\S+) \(bind (\S+)\)",
        "pack_offered": r"item pack (\w+) offered to '([^']+)'",
        "lan_port": r"Started serving on (\d+)",
        "guest_lost": r"(\w+) lost connection: (.*)",
        "playtest": r"SMOKEHARNESS_BOOT_TEST: (PASS|FAIL).*",
    },
    "guest": {
        "pack_download_fail": r"(?i)(failed to download|download.*fail|Failed to (?:apply|load) .*pack).*",
        "pack_download": r"(?i)(downloading|downloaded|Pack download).*resource.*|server_resource_packs.*",
        "disconnected": r"(?i)(disconnect\w*|Connection lost|lost connection).*",
        "connecting": r"Connecting to (\S+)",
    },
}


def summarize(out):
    s = {}
    for role, pats in PATTERNS.items():
        text = read(out / role / "latest.log") + "\n" + read(out / role / "stdout.log")
        for k, rx in pats.items():
            found = sorted(set(m.group(0).strip()[:300] for m in re.finditer(rx, text)))
            s[f"{role}.{k}"] = found[:8]
    return s


if __name__ == "__main__":
    main()
