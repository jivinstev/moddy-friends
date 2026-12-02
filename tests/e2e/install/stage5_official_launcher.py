#!/usr/bin/env python3
"""Stage 5: Mojang's official Minecraft Launcher on Linux, opened on the folder a `join` wrote, WITHOUT signing in.

    python3 tests/e2e/install/stage5_official_launcher.py [--work DIR] [--mcdir DIR] [--wait 60]

Question: does the profile list show "Play with <host>" before any login, or is everything behind the Microsoft
login? Nothing here signs in or handles a credential; the launcher is stopped after the screenshots.

Getting the launcher: Mojang's Linux download (launcher.mojang.com/download/Minecraft.tar.gz) is the first choice.
When that host cannot be reached, the same launcher comes from Mojang's own update channel, the one the launcher's
bootstrap reads: launchermeta.mojang.com/v1/products/launcher/<id>/linux.json names the `launcher-bootstrap` manifest
(the `minecraft-launcher` executable the tarball holds) on piston-meta.mojang.com, each file fetched from
piston-data.mojang.com and checked against its sha1; the bootstrap then downloads the launcher core itself.
The launcher core needs libsecret-1.so.0 (Debian/Ubuntu: libsecret-1-0); without it the bootstrap says "Couldn't load
launcher core ... LoadErrorNotPresent" and exits. The first start downloads the core into <mcdir>/launcher/ and exits
(self-update); run this twice on a fresh folder.
The launcher runs under our own Xvfb with `--workDir <mcdir>` (default: stage 1's folder); screenshots at 20 s and at
--wait seconds land in <work>/shots/. The launcher, like the game, holds /tmp/mc-client.lock.
"""
import argparse, hashlib, json, os, pathlib, shutil, subprocess, sys, tarfile, time, urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import e2e_common as E  # noqa: E402

TARBALL = "https://launcher.mojang.com/download/Minecraft.tar.gz"
PRODUCT = "https://launchermeta.mojang.com/v1/products/launcher/6f083b80d5e6fabbc4236f81d0d8f8a350c665a9/linux.json"


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "moddy-friends-e2e"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def fetch_launcher(dest, log):
    """-> (path of the launcher executable, how it was got)"""
    dest.mkdir(parents=True, exist_ok=True)
    try:
        blob = get(TARBALL)
        (dest / "Minecraft.tar.gz").write_bytes(blob)
        with tarfile.open(dest / "Minecraft.tar.gz") as t:
            t.extractall(dest / "tarball")
        exe = next((p for p in (dest / "tarball").rglob("minecraft-launcher") if p.is_file()), None)
        return exe, "Minecraft.tar.gz"
    except OSError as e:
        log(f"   {TARBALL}: {e} -- using Mojang's launcher update channel")
    prod = json.loads(get(PRODUCT))
    entry = prod["launcher-bootstrap"][0]
    man = json.loads(get(entry["manifest"]["url"]))
    core = dest / "launcher-bootstrap"
    n = 0
    for rel, f in sorted(man["files"].items()):
        p = core / rel
        if f["type"] == "directory":
            p.mkdir(parents=True, exist_ok=True)
            continue
        if f["type"] == "link":
            continue
        raw = f["downloads"]["raw"]
        if not (p.is_file() and hashlib.sha1(p.read_bytes()).hexdigest() == raw["sha1"]):
            data = get(raw["url"])
            if hashlib.sha1(data).hexdigest() != raw["sha1"]:
                raise SystemExit(f"{rel}: sha1 differs from Mojang's manifest")
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(data)
            n += 1
        if f.get("executable"):
            p.chmod(0o755)
    for rel, f in man["files"].items():
        if f["type"] == "link" and not (core / rel).exists():
            (core / rel).symlink_to(f["target"])
    log(f"   launcher-bootstrap {entry['version']['name']}: {len(man['files'])} entries, {n} fetched")
    return core / "minecraft-launcher", f"launcher-bootstrap {entry['version']['name']} (update channel)"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default=str(E.DEFAULT_WORK))
    ap.add_argument("--mcdir", help="the folder a join wrote (default: <work>/dotminecraft from stage 1)")
    ap.add_argument("--wait", type=int, default=60)
    a = ap.parse_args()
    work = pathlib.Path(a.work)
    mcdir = pathlib.Path(a.mcdir or work / "dotminecraft")
    out = work / "stage5"
    log = lambda *x: print(*x, flush=True)
    exe, how = fetch_launcher(out / "launcher", log)
    if not exe or not exe.is_file():
        log("BLOCKED: no launcher executable")
        return 1
    profiles_before = (mcdir / "launcher_profiles.json").read_bytes()
    shots = []
    with E.game_lock(log), E.Xvfb() as x:
        env = dict(os.environ, DISPLAY=x.display, LIBGL_ALWAYS_SOFTWARE="1")
        with open(out / "launcher.log", "wb") as lf:
            p = subprocess.Popen([str(exe), "--workDir", str(mcdir)], cwd=str(exe.parent), stdout=lf,
                                 stderr=subprocess.STDOUT, env=env, start_new_session=True)
            for t in (20, a.wait):
                time.sleep(max(0, t - (20 if t != 20 else 0)))
                s = x.shot(work / "shots" / f"stage5-launcher-{t}s.png")
                shots.append(str(s) if s else None)
                log(f"   {t}s: launcher {'running' if p.poll() is None else f'exited {p.returncode}'}; shot {s}")
            alive = p.poll() is None
            if alive:
                os.killpg(p.pid, 15)
                try:
                    p.wait(20)
                except subprocess.TimeoutExpired:
                    os.killpg(p.pid, 9)
    changed = (mcdir / "launcher_profiles.json").read_bytes() != profiles_before
    res = {"launcher": how, "exe": str(exe), "alive_at_end": alive, "shots": shots,
           "profiles_file_changed_by_launcher": changed}
    (out / "results.json").write_text(json.dumps(res, indent=2), encoding="utf-8")
    log(json.dumps(res, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
