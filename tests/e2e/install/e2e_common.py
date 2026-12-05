"""Shared harness for the install end-to-end stages (tests only; nothing here ships in the installer).

The offline launch below is a TEST HARNESS: it boots a game folder the installer made with an offline test user under
Xvfb, through the vendored mc-mod-version-upgrade launch code (real-install.py `build_launch` / `run_once`). The
installer itself never launches the game and never uses offline mode (CLAUDE.md); keep it that way.

Every game launch, and the NeoForge installer run inside `join`, holds /tmp/mc-client.lock (flock), so only one game
runs on the machine at a time when another test worker shares it.
"""
import contextlib, fcntl, json, os, pathlib, re, shutil, subprocess, sys, threading, time

ROOT = pathlib.Path(__file__).resolve().parents[3]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from moddy_friends import invite as V  # noqa: E402
from moddy_friends.mmvu import FM, IP, PI, RI  # noqa: E402

LOCK = "/tmp/mc-client.lock"
# Scratch output: $E2E_WORK, else tests/e2e/install/out/ (gitignored). Game files, jars and logs land there.
DEFAULT_WORK = pathlib.Path(os.environ.get("E2E_WORK") or (pathlib.Path(__file__).resolve().parent / "out"))
TEST_UUID = "e2e0e2e0e2e0e2e0e2e0e2e0e2e0e2e0"
BUNDLE = sorted((ROOT / "bundles").glob("*.json"))[-1]


def load_bundle(path=BUNDLE):
    return json.loads(pathlib.Path(path).read_text(encoding="utf-8"))


@contextlib.contextmanager
def game_lock(log=print):
    """flock(2) on /tmp/mc-client.lock, the same lock `flock /tmp/mc-client.lock <cmd>` takes."""
    f = open(LOCK, "a+")
    t0 = time.time()
    fcntl.flock(f, fcntl.LOCK_EX)
    waited = time.time() - t0
    if waited > 2:
        log(f"  (waited {waited:.0f}s for {LOCK})")
    try:
        yield
    finally:
        fcntl.flock(f, fcntl.LOCK_UN)
        f.close()


def du(path):
    """Bytes under `path` (0 when absent)."""
    total = 0
    for dp, _dn, fn in os.walk(str(path)):
        for n in fn:
            try:
                total += os.lstat(os.path.join(dp, n)).st_size
            except OSError:
                pass
    return total


def mb(n):
    return f"{n / 1e6:.0f} MB"


def java_exe():
    home = os.environ.get("JAVA_HOME")
    exe = pathlib.Path(home) / "bin" / "java" if home else None
    return str(exe) if exe and exe.is_file() else (shutil.which("java") or "java")


# the checkout's bundles (F27: the installer otherwise reads the published ones; the bundle under test may not be)
BUNDLE_DIR = ["--bundle-dir", str(ROOT / "bundles")]


def installer(home=None):
    """The installer as a player runs it, `java -jar moddy-friends.jar`: $MODDY_FRIENDS_INSTALLER_JAR, else
    java/build/moddy-friends.jar (built with `java java/Build.java jar` when missing). `home`: a scratch home folder
    (Java reads its home from user.home, not $HOME). -> the command's first words."""
    jar = pathlib.Path(os.environ.get("MODDY_FRIENDS_INSTALLER_JAR") or ROOT / "java/build/moddy-friends.jar")
    if not jar.is_file():
        subprocess.run([java_exe(), str(ROOT / "java/Build.java"), "jar"], cwd=str(ROOT), check=True)
    return [java_exe()] + ([f"-Duser.home={home}"] if home else []) + ["-jar", str(jar)]


def friends(args, cwd=ROOT, timeout=3600):
    """Run the installer as a player would. -> (exit code, combined output, seconds)."""
    t0 = time.time()
    r = subprocess.run(installer() + list(args) + BUNDLE_DIR, cwd=str(cwd), capture_output=True, stdin=subprocess.DEVNULL,
                       text=True, encoding="utf-8", timeout=timeout)
    return r.returncode, r.stdout + r.stderr, time.time() - t0


def invitation(b, mc, moddy="release", worlds=(), name="E2eHost"):
    """A real v1 invitation for bundle `b`, Minecraft `mc`: its NeoForge, and its Moddy full release (or None)."""
    v = b["versions"][mc]
    m = None
    if moddy and v.get("moddy"):
        r = v["moddy"].get(moddy)
        m = r["version"] if r else None
    return V.encode({"host": {"name": name, "uuid": TEST_UUID}, "mc": mc, "neo": v["neoforge"], "bundle": b["id"],
                     "moddy": m, "worlds": list(worlds) if m else []})


class Xvfb:
    """Our own X display, so a screenshot can be taken of it while the game runs."""

    def __init__(self, num=None):
        self.num = num or (90 + os.getpid() % 100)
        self.proc = None

    def __enter__(self):
        self.proc = subprocess.Popen(["Xvfb", f":{self.num}", "-screen", "0", "1280x720x24", "-nolisten", "tcp"],
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1.5)
        return self

    @property
    def display(self):
        return f":{self.num}"

    def shot(self, out):
        out = pathlib.Path(out)
        out.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["import", "-display", self.display, "-window", "root", str(out)], check=False,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
        return out if out.is_file() else None

    def __exit__(self, *exc):
        if self.proc:
            self.proc.terminate()
            try:
                self.proc.wait(10)
            except subprocess.TimeoutExpired:
                self.proc.kill()


def jar_ids(mods_dir):
    out = {}
    for p in sorted(pathlib.Path(mods_dir).glob("*.jar")):
        try:
            out[p.name] = sorted(IP.jar_modids(p.read_bytes()))
        except Exception as e:  # noqa: BLE001 - recorded, not fatal
            out[p.name] = [f"<unreadable: {e}>"]
    return out


def loaded(text):
    """Mod ids the log shows loaded: MMVU's reading (FML's Mod List, `mod/<id>` packs) plus every id of a
    comma-joined pack (`mod/voicechat,voicechat_api`), which that reading stops short of. (Essential, in the bundles up
    to 2026-12-02.2, loaded through its own loader and showed only as the `mod/essential` pack.)"""
    out = set(RI.loaded_mods(text))
    for m in re.finditer(r"Reloading ResourceManager: (.*)", text):
        for grp in re.findall(r"\bmod/([a-z0-9_.,-]+)", m.group(1)):
            out |= set(grp.split(","))
    return out


def expected_ids(inv):
    """The mod ids an install of invitation `inv` must load."""
    ids = ["e4all", "voicechat", "automodpack"] + (["moddingfromamod"] if inv["moddy"] else [])
    return ids + [{"isle": "moddyisle", "arena": "moddyarena"}[w] for w in inv["worlds"]]


def boot(mcdir, vid, comp, game_dir, modids, outdir, shot_path, timeout=900, extra_game_args=(), done=None,
         shot_delay=6, log=print):
    """Offline test boot of `game_dir` with NeoForge version `vid` under our own Xvfb; a screenshot `shot_delay`
    seconds after `done(text)` first holds (default: the title screen). -> dict with verdict, detail, seconds, shot."""
    plat = RI.Plat.host()
    java = RI.java_exe(mcdir, comp, plat)
    argv, missing = RI.build_launch(mcdir, vid, game_dir, plat, java, None, "3G", "E2eTester")
    if missing:
        return {"verdict": "FAIL", "detail": f"{len(missing)} missing file(s), e.g. {missing[0]}", "seconds": 0,
                "shot": None}
    argv = argv + list(extra_game_args)
    opts = pathlib.Path(game_dir) / "options.txt"
    if not opts.exists():
        opts.write_text("onboardAccessibility:false\n", encoding="utf-8")
    title = lambda t: bool(RI.TITLE_SOUND.search(t) and RI.TITLE_ATLAS.search(t))
    want = done or title
    state = {"shot": None, "fired": False}
    with game_lock(log), Xvfb() as x:
        env = dict(os.environ, DISPLAY=x.display, LIBGL_ALWAYS_SOFTWARE="1", SDL_VIDEO_FORCE_EGL="1",
                   ALSOFT_DRIVERS="null")

        def judge(text):
            hit = want(text)
            fatal = bool(RI.FATAL_LOG.search(text))
            if hit and not state["fired"]:
                state["fired"] = True
                threading.Timer(shot_delay, lambda: state.update(shot=x.shot(shot_path))).start()
            # run_once stops 5 s after done() first holds: hold it back until the screenshot is taken
            return fatal or (hit and state["shot"] is not None)

        text, err, crash, secs, rc = RI.run_once(argv, game_dir, outdir, timeout, judge, plat, env=env)
    verdict, detail = RI.judge_boot(text, err, crash, [])
    seen = loaded(text)
    lost = [m for m in modids if m not in seen]
    if verdict == "PASS":
        detail = "title screen reached; loaded " + ", ".join(modids)
        if lost:
            verdict, detail = "FAIL", "not loaded: " + ", ".join(lost)
    if done and verdict == "PASS" and not done(text):
        verdict, detail = "TIMEOUT", "title reached but the extra condition was not"
    if verdict == "TIMEOUT" and rc not in (None, 0) and secs < timeout:
        verdict, detail = "FAIL", RI.native_crash(err + "\n" + text) or f"the game exited ({rc}) before a verdict"
    return {"verdict": verdict, "detail": detail, "seconds": secs, "shot": str(state["shot"]) if state["shot"] else None,
            "loaded": sorted(seen), "log_dir": str(outdir)}
