#!/usr/bin/env python3
"""The friends end-to-end harness: two real Minecraft games, installed by this repository's installer (the jar,
java/build/moddy-friends.jar: `java java/Build.java jar` builds it, and the harness does when it is missing), a host and a
friend, through e4all, AutoModpack and the Moddy Friends join rule (tests/e2e/friends/README.md is the runbook).

    python3 tests/e2e/friends/harness.py --mc 1.21.8 --moddyfriends mod/build/libs/moddyfriends-1.21.8-0.1.0.jar
        [--session stub|real] [--lobby local|prod] [--credentials DIR] [--path relay|lan]
        [--break join-rule] [--work DIR] [--out DIR] [--seed-minecraft DIR] [--installer-jar JAR]

Tier 1 (the public CI, no accounts, no secrets) is the default: --session stub --lobby local. Tier 2 is the same run
with --session real --lobby prod --credentials DIR, started by the maintainer from their own infrastructure.

--path relay  the friend joins through e4all's relay (the address e4all gives the host), as a friend on the internet
              does; the invite, the lobby and the next-session checks need it. The CI default.
--path lan    the friend joins the host's LAN port on 127.0.0.1: for a machine that cannot reach e4all's relay. The
              checks that need the relay are SKIP, never PASS.
--smoke       tier 2's short pass: only what needs a real signed-in account (verdict.SMOKE_CHECKS): the host opens,
              the lobby, the refusal and its words on the friend's screen, the host adding the friend by NAME from
              Friends (the game's own name lookup), the friend joining, the log rule. No voice, AutoModpack checks,
              guest commands, next session or made-up account: tier 1 has checked those on the same build.
--host-mod JAR  (repeatable) on demand, never CI: a short run of its own instead of the sessions above. The host
              starts with JAR in its mods/, the friend (already on the host's list) joins through the relay and
              AutoModpack brings it; then the host closes, deletes JAR, starts again, and the friend joins once more.
              Checks that the friend's game loaded JAR's mods with JAR's exact bytes, and then that it no longer loads
              them and keeps no copy in its game folder (AutoModpack's own store keeps old files for a rollback). Bring a jar found on neither Modrinth nor CurseForge to exercise AutoModpack's
              "not found" risk screen too.
--with-moddy  install Moddy and every Moddy Worlds world the bundle has a full release of, on both sides (the default
              installs neither: --no-moddy).
--friend-bundle ID  on demand, never CI: a short run of its own. The friend installed EARLIER, from bundle ID (a
              self-invitation naming it, as an invitation from a host still on ID would), and does not run the
              installer again; the host installs --bundle. The friend (on the host's list) joins through the relay and
              AutoModpack's sync, then starts its game alone and opens a world of its own. Since F29 the host's
              AutoModpack carries no Moddy or Moddy Worlds jar: the friend joins with its OWN versions, sees no "not
              found" risk screen, and loads its own versions alone too. Records the Moddy and Worlds versions each
              launch loaded, any duplicate-mod failure, and every Moddy and Worlds jar left in the friend's game
              folder. With --with-moddy, the run that asks whether a friend on an older bundle can play.
--break join-rule   the negative control: build Moddy Friends from mod/ with the join rule turned off (every guest
              admitted) and run with that jar. The run must go red, on the join-rule checks.

Writes $OUT/result.json (every check: PASS, FAIL or SKIP, with what it saw), $OUT/summary.md, both games' logs, every
screenshot. Exit 0 only when no check failed. Linux only (Xvfb, xdotool, ImageMagick's import). Python 3.9, standard
library only; the game launch is the vendored mc-mod-version-upgrade code (vendor/mmvu), the host is driven by the
Gate C carrier's playtest mode (downloaded, pinned by sha256).
"""
import argparse, base64, difflib, hashlib, json, os, pathlib, re, shutil, signal, subprocess, sys, threading, time
import urllib.error, urllib.parse, urllib.request

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[2]
LAN = HERE.parent / "lan"                       # the LAN rig's pieces this harness reuses: the audio rig, the tone
for p in (ROOT, ROOT / "lobby", HERE):
    if str(p) not in sys.path:
        sys.path.insert(0, str(p))

from moddy_friends import invite as V           # noqa: E402
from moddy_friends.mmvu import PI, RI           # noqa: E402
from moddy_friends.net import Net               # noqa: E402
import credentials as CR                        # noqa: E402
import verdict as VD                            # noqa: E402
import standin as SI                            # noqa: E402
import client as LC                             # noqa: E402  lobby/client.py

# The Gate C carrier (mc-mod-version-upgrade, MIT): its playtest mode drives the host's game. Downloaded at run time
# from that repository's release and checked against this sha256; never committed here.
CARRIER_RELEASE = "https://github.com/jivinstev/mc-mod-version-upgrade/releases/download/gatec-carrier-v12/"
# every gatec-carrier-<mc>.jar in that release, by the sha256 GitHub lists for its asset
CARRIER_SHA256 = {
    "1.21.1": "3cc0d1116f0a2410a8c2244bf11cb77bb2c5692243c62a639bcdace202743958",
    "1.21.3": "948d4e341593cca68d09b16a2b69d3b3f9393f4c95e2070b1d034019105cfb7a",
    "1.21.4": "2e7da96955db00b4f0a0346d51fb8177b95c42ba0bb7493a66dc267201dcf67f",
    "1.21.5": "f3e3e730e015f0503836d3d8224f3b7d18a43f4f300b75b8ea1094c3ac49a619",
    "1.21.8": "77f8508d01b4cbeb15fe9687d8cc3231bf8db891c3afcae87218d392d662c0e1",
    "1.21.10": "0929eaa060c96c6295c26076e252c393f6c5b49af4225901b2c3a0cc488f59a1",
    "1.21.11": "1efd2728a5b05b5417f7d7bd1588f76b9da0874070e07ada93ca6e161c494e40",
    "26.1.2": "13605c230e71a849c2749a32a21e92b99a13bd3754819afe2e2d1150c0264ec2",
    "26.2": "41126724da46593efa8f8e7873257ef80e16e33a0dd158009df4787091bb4177",
    "26.3": "3d4be5af8390e3247c765ef564dd7deaee1fb5bc420ac6c5ade65f2447fec9a5",
}

STUB_NAMES = {"host": "TestHost", "friend": "TestFriend", "madeup": "MadeUp"}
PROD_LOBBY = "https://friends.moddythewishwatch.com"
REFUSED = "You can't join this game."


def refused_in(host_log, name):
    """The host refused `name` with REFUSED. Two lines can say so: "Disconnecting NAME (...): REFUSED" is written
    whenever the host refuses; "NAME (...) lost connection: REFUSED" only when the guest has not already closed the
    connection itself (through e4all's relay it sometimes has, and that line then says "Disconnected")."""
    n, r = re.escape(name), re.escape(REFUSED)
    return bool(re.search(r"Disconnecting " + n + r" \(.*\): " + r, host_log)
                or re.search(n + r" \(.*\) lost connection: " + r, host_log))
REFUSED_WORDS = re.compile(r"(?i)can.?t\s+join\s+this\s+game")
REFUSED_LINE = "you can't join this game"


def says_refused(text):
    """The refusal's words are on the screen: exactly, or as Tesseract misreads Minecraft's font a letter or two at a
    time ("You can't Jain this gare." on 1.21.10): any run of five words, its second "can't", within a 0.8 similarity
    of the line."""
    if REFUSED_WORDS.search(text):
        return True
    words = re.sub(r"[^a-z' ]+", " ", text.lower()).split()
    # the negation must be read as one: "can join" is the opposite sentence, a letter away
    return any(len(words) > i + 1 and re.fullmatch(r"c[a-z]n'?t", words[i + 1])
               and difflib.SequenceMatcher(None, " ".join(words[i:i + 5]), REFUSED_LINE).ratio() >= 0.8
               for i in range(len(words)))


def screen_text(png):
    """The words on a screenshot (Tesseract OCR on a grey, doubled, thresholded copy: Minecraft's white text on its dark
    background reads cleanly that way on every version tested), or None when tesseract or ImageMagick is missing."""
    if not (shutil.which("tesseract") and shutil.which("convert")) or not png or not pathlib.Path(png).is_file():
        return None
    prep = pathlib.Path(png).with_name(pathlib.Path(png).stem + ".ocr.png")
    try:
        subprocess.run(["convert", str(png), "-colorspace", "Gray", "-resize", "200%", "-threshold", "60%", "-negate",
                        str(prep)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
        r = subprocess.run(["tesseract", str(prep), "-", "--psm", "6"], capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=60)
        return " ".join(r.stdout.split()) if r.returncode == 0 else None
    except (subprocess.SubprocessError, OSError):
        return None
    finally:
        prep.unlink(missing_ok=True)


def message_check(ctx, cid, title, outcome):
    """The refused player's own screen says REFUSED: the host's log can say it while the player sees a bare
    "Disconnected" (the friend's game logs no reason for a refusal at login, so the frame is the only witness)."""
    if outcome != "refused":
        return ctx.checks.add(cid, title, False, skip="the player was not refused")
    text = screen_text(ctx.refused_shot)
    if text is None:
        return ctx.checks.add(cid, title, False, skip="no OCR (install tesseract-ocr and imagemagick)")
    return ctx.checks.add(cid, title, says_refused(text),
                          f"{ctx.refused_shot.name}: \"{text[:120]}\"")


# each game's own data home, named so no path in a log line spells a player's name (the F20 log rule)
XDG_DIRS = {"host": "g1", "friend": "g2", "madeup": "g3"}
DISPLAYS = {"host": 71, "friend": 72, "madeup": 73}


# ── checks ──────────────────────────────────────────────────────────────────────────────────────────────────────────
class Checks:
    """Every check's verdict, in the order they ran. A check is PASS, FAIL or SKIP (with why); never silently absent."""

    def __init__(self, out, mc=None):
        self.out, self.rows, self.mc = out, [], mc

    def add(self, cid, title, ok, detail="", skip=None):
        v = "SKIP" if skip else ("PASS" if ok else "FAIL")
        known = VD.known_issue(cid, self.mc) if v == "FAIL" else None
        if known:                                   # a filed, known failure: reported, never hidden, not a FAIL
            v, detail = "KNOWN", f"known issue {known}; {detail}".rstrip("; ")
        row = {"id": cid, "title": title, "verdict": v, "detail": skip or detail}
        self.rows.append(row)
        print(f"[{v}] {cid}: {title}" + (f" -- {row['detail']}" if row["detail"] else ""), flush=True)
        return ok

    def failed(self):
        return [r for r in self.rows if r["verdict"] == "FAIL"]

    def get(self, cid):
        return next((r for r in self.rows if r["id"] == cid), None)


# ── small helpers ───────────────────────────────────────────────────────────────────────────────────────────────────
def read(p):
    try:
        return pathlib.Path(p).read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def sha256(p):
    return hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest()


def fetch_carrier(mc, dest):
    want = CARRIER_SHA256.get(mc)
    if not want:
        raise SystemExit(f"no pinned Gate C carrier for Minecraft {mc} (CARRIER_SHA256 in {pathlib.Path(__file__).name})")
    dest = pathlib.Path(dest)
    if not (dest.is_file() and sha256(dest) == want):
        data = RI.http_get(CARRIER_RELEASE + f"gatec-carrier-{mc}.jar", {"User-Agent": "moddy-friends-e2e"})
        if hashlib.sha256(data).hexdigest() != want:
            raise SystemExit("the Gate C carrier's sha256 does not match the pin: refusing to run it")
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
    return dest


def break_join_rule(src_mod, work):
    """The negative control's jar: mod/ copied, JoinRule.decide made to admit everyone, built. -> the jar."""
    dst = pathlib.Path(work) / "broken-mod"
    if dst.exists():
        shutil.rmtree(dst)
    shutil.copytree(src_mod, dst, ignore=shutil.ignore_patterns("build", ".gradle", "run"))
    patch_join_rule(dst / "src/main/java/moddyfriends/mod/core/JoinRule.java")
    gradle = os.environ.get("GRADLE", "gradle")
    # the pure tests would (rightly) fail on the broken rule: build the jar alone
    subprocess.run([gradle, "-p", str(dst), "--no-daemon", "-q", "jar"], check=True)
    jars = sorted((dst / "build/libs").glob("moddyfriends-*.jar"))
    if not jars:
        raise SystemExit("the broken control's jar was not built")
    return jars[0]


def patch_join_rule(java_file):
    """Turn the join rule off: decide() admits every player. Refuses if the source no longer has the line it changes."""
    p = pathlib.Path(java_file)
    s = p.read_text(encoding="utf-8")
    anchor = "if (isHost) return Verdict.ADMIT;"
    if anchor not in s:
        raise SystemExit(f"{p}: the join rule changed; update patch_join_rule")
    p.write_text(s.replace(anchor, "if (true) return Verdict.ADMIT; // E2E NEGATIVE CONTROL: the join rule is OFF", 1),
                 encoding="utf-8")


def audio_rig(ctx, *args, wait=True):
    env = dict(os.environ, LAN_PULSE_DIR=str(ctx.work / "pulse"))
    cmd = ["bash", str(LAN / "audio-rig.sh")] + list(args)
    if not wait:
        return subprocess.Popen(cmd, env=env, cwd=str(ctx.out), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return subprocess.run(cmd, env=env, cwd=str(ctx.out), capture_output=True, text=True, encoding="utf-8")


def tone_found(ctx, wav, freq):
    r = subprocess.run([sys.executable, str(LAN / "tone-detect.py"), str(wav), "--freq", str(freq)],
                       capture_output=True, text=True, encoding="utf-8")
    try:
        return json.loads(r.stdout.strip().splitlines()[-1])
    except (ValueError, IndexError):
        return {"detected": False, "why": (r.stderr or r.stdout).strip()[-200:]}


def voice_checks(ctx):
    """Simple Voice Chat both ways (lan/voice-measure.sh's sequence): a 440 Hz tone into the host's microphone while
    the friend's speaker is recorded, 660 Hz the other way, and a silent control first."""
    ck, o = ctx.checks, ctx.out / "voice"
    o.mkdir(parents=True, exist_ok=True)
    time.sleep(20)                                  # Simple Voice Chat connects its own channel after the join
    audio_rig(ctx, "record", "guest", "6", str(o / "control-friend-hears-nothing.wav"))
    t = audio_rig(ctx, "tone", "host", "440", "24", wait=False)
    time.sleep(4)
    audio_rig(ctx, "record", "guest", "15", str(o / "host-to-friend-440.wav"))
    t.wait()
    time.sleep(2)
    t = audio_rig(ctx, "tone", "guest", "660", "24", wait=False)
    time.sleep(4)
    audio_rig(ctx, "record", "host", "15", str(o / "friend-to-host-660.wav"))
    t.wait()
    c = tone_found(ctx, o / "control-friend-hears-nothing.wav", 440)
    h = tone_found(ctx, o / "host-to-friend-440.wav", 440)
    f = tone_found(ctx, o / "friend-to-host-660.wav", 660)
    (o / "tones.json").write_text(json.dumps([c, h, f], indent=2), encoding="utf-8")
    d = lambda r: f"{r.get('windows_with_tone', '?')} windows, {r.get('tone_over_floor_db', '?')} dB" if "why" not in r else r["why"]
    ck.add("voice.control", "voice: the silent control hears no tone", not c.get("detected") and "why" not in c, d(c))
    ck.add("voice.host-to-friend", "voice: the friend hears the host (a 440 Hz tone)", bool(h.get("detected")), d(h))
    ck.add("voice.friend-to-host", "voice: the host hears the friend (a 660 Hz tone)", bool(f.get("detected")), d(f))


def exclude_from_pack(game_dir, glob):
    """The test rig's own jar (the Gate C carrier) stays out of the host's AutoModpack pack: a friend never gets it.
    Adds `glob` to server.conf's exclude list, as Moddy Friends adds its own jar."""
    conf = pathlib.Path(game_dir) / "automodpack/server.conf"
    text = read(conf)
    new, n = re.subn(r"(?m)^(\s*exclude:\s*\[)(.*)\]\s*$", lambda m: m.group(1) + m.group(2) + ", " + glob + "]", text, count=1)
    if n != 1:
        raise SystemExit(f"{conf}: no exclude list to add the test rig's jar to")
    conf.write_text(new, encoding="utf-8")


def hardlink_tree(src, dst):
    """cp -al: the Minecraft files a second 'computer' shares, without copying gigabytes."""
    for dp, dn, fn in os.walk(src):
        rel = pathlib.Path(dp).relative_to(src)
        (dst / rel).mkdir(parents=True, exist_ok=True)
        for n in fn:
            t = dst / rel / n
            if not t.exists():
                try:
                    os.link(os.path.join(dp, n), t)
                except OSError:
                    shutil.copy2(os.path.join(dp, n), t)


def jar_mod_ids(jar):
    """The mod ids a jar declares: each [[mods]] table's modId in META-INF/neoforge.mods.toml (or mods.toml)."""
    import zipfile
    with zipfile.ZipFile(jar) as z:
        names = set(z.namelist())
        name = next((n for n in ("META-INF/neoforge.mods.toml", "META-INF/mods.toml") if n in names), None)
        if not name:
            return []
        text = z.read(name).decode("utf-8", "replace")
    return mods_toml_ids(text)


def mods_toml_ids(text):
    """The modId of every [[mods]] table in a mods.toml (a [[dependencies.X]] table's modId is not one)."""
    ids = []
    for block in re.split(r"(?m)^\s*\[\[", text)[1:]:
        if re.match(r"\s*mods\s*\]\]", block):
            m = re.search(r"""(?m)^\s*modId\s*=\s*["']([^"']+)["']""", block)
            if m:
                ids.append(m.group(1))
    return ids


def mod_loaded(game, modid):
    """-> what shows that the game's current launch loaded `modid` (its log), or None."""
    t = game.text()
    if modid in RI.loaded_mods(t) or re.search(r"\bmod/" + re.escape(modid) + r"\b", t):
        return "latest.log"
    return None


def copies_of(root, digest, size):
    """Every file under root with this sha256, by its path under root (any name: AutoModpack keeps its own copies)."""
    out = []
    for dp, _, fn in os.walk(root):
        for n in sorted(fn):
            f = pathlib.Path(dp) / n
            try:
                if f.stat().st_size == size and sha256(f) == digest:
                    out.append(f.relative_to(root).as_posix())
            except OSError:
                pass
    return sorted(out)


def player_copies(ctx, game, hm):
    """A host mod's copies on the player's computer: in the game's folder, and in AutoModpack's shared data (under the
    game's XDG_DATA_HOME)."""
    xdg = ctx.work / "xdg" / XDG_DIRS[game.role]
    return (["game/" + x for x in copies_of(game.dir, hm["sha256"], hm["size"])]
            + (["data/" + x for x in copies_of(xdg, hm["sha256"], hm["size"])] if xdg.is_dir() else []))


def released_worlds(b, mc):
    """The Moddy Worlds worlds bundle `b` has a full release of for Minecraft `mc`, in the installer's order."""
    ws = (b["versions"].get(mc) or {}).get("worlds") or {}
    return [w for w in ("isle", "arena") if (ws.get(w) or {}).get("release")]


def released_moddy(b, mc):
    """The Moddy version bundle `b` pins as the full release for `mc`, or None."""
    rel = ((b["versions"].get(mc) or {}).get("moddy") or {}).get("release")
    return rel.get("version") if rel else None


def self_invitation(acc, b, mc, with_moddy):
    """An invitation from `acc` naming bundle `b` (a host on that bundle): with Moddy and its released worlds, or none."""
    v = b["versions"][mc]
    moddy = released_moddy(b, mc) if with_moddy else None
    return V.encode({"host": {"name": acc["name"], "uuid": acc["uuid"]}, "mc": mc, "neo": v["neoforge"],
                     "bundle": b["id"], "moddy": moddy, "worlds": released_worlds(b, mc) if moddy else []})


MODDY_IDS = ("moddingfromamod", "moddyisle", "moddyarena")      # Moddy, and the Moddy Worlds worlds


def loaded_versions(text):
    """{mod id: [versions]} for Moddy and the Worlds, as a launch's log lists them: NeoForge's mod-file lines
    ("Found mod file ... jar") and the mod list's "| id | version |" rows. More than one version for an id is a
    duplicate."""
    out = {}
    for mid in MODDY_IDS:
        vs = re.findall(r"\|\s*" + mid + r"\s*\|\s*([0-9][^|\s]*)", text)
        vs += re.findall(r"\b" + mid + r"-([0-9][0-9A-Za-z.+-]*?)(?:%2B|\+)mc", text) if not vs else []
        if vs:
            out[mid] = sorted(set(vs))
    return out


DUPLICATE = re.compile(r"(?i)duplicate mods?|found duplicate|more than one (?:mod|version)|ModLoadingException|"
                       r"mod file .* is duplicated|Mod ID '[a-z0-9_]+' .* already")


def moddy_jars(game_dir, xdg=None):
    """Every Moddy or Moddy Worlds jar on the player's computer: [(where, file name, version, size)], where is the path
    under the game folder ('game/...') or under AutoModpack's shared data ('data/...'). A jar is known by its name in
    the game folder, and by its mod ids in AutoModpack's data, whose object store names files by their sha1 (that is
    where the mods it takes out of mods/ are kept)."""
    out = []
    for tag, root in (("game", pathlib.Path(game_dir)), ("data", pathlib.Path(xdg) if xdg else None)):
        if root is None or not root.is_dir():
            continue
        for dp, _, fn in sorted(os.walk(root)):
            for n in sorted(fn):
                f = pathlib.Path(dp) / n
                if n.endswith(".jar") and re.match(r"(moddingfromamod|moddyisle|moddyarena)", n):
                    pass
                elif tag == "data" and not n.endswith((".json", ".jsonl", ".lock", ".conf")) and is_moddy_jar(f):
                    pass
                else:
                    continue
                out.append((tag + "/" + f.relative_to(root).as_posix(), n, jar_version(f), f.stat().st_size))
    return out


def is_moddy_jar(f):
    """A file (any name) that is a jar declaring Moddy's or a Moddy Worlds world's mod id."""
    import zipfile
    try:
        if f.stat().st_size < 22 or f.read_bytes()[:2] != b"PK":
            return False
        return bool(set(jar_mod_ids(f)) & set(MODDY_IDS))
    except (OSError, zipfile.BadZipFile, KeyError):
        return False


def jar_version(jar):
    """A jar's version: META-INF/neoforge.mods.toml's first version = "...", or its manifest's Implementation-Version."""
    import zipfile
    try:
        with zipfile.ZipFile(jar) as z:
            names = set(z.namelist())
            if "META-INF/neoforge.mods.toml" in names:
                m = re.search(r"""(?m)^\s*version\s*=\s*["']([^"']+)["']""",
                              z.read("META-INF/neoforge.mods.toml").decode("utf-8", "replace"))
                if m and "${" not in m.group(1):
                    return m.group(1)
            if "META-INF/MANIFEST.MF" in names:
                m = re.search(r"(?m)^Implementation-Version:\s*(\S+)", z.read("META-INF/MANIFEST.MF").decode("utf-8", "replace"))
                if m:
                    return m.group(1)
    except (OSError, zipfile.BadZipFile):
        pass
    return "?"


def amp_fingerprint(game_dir):
    """The SHA-256 fingerprint of AutoModpack's certificate in a host's game folder (64 hex), or None."""
    pem = read(pathlib.Path(game_dir) / "automodpack/credentials/certificate.crt")
    m = re.search(r"-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", pem, re.S)
    if not m:
        return None
    return hashlib.sha256(base64.b64decode("".join(m.group(1).split()))).hexdigest()


# ── one game ────────────────────────────────────────────────────────────────────────────────────────────────────────
class Xvfb:
    def __init__(self, num):
        self.num, self.proc = num, None
        lock = pathlib.Path(f"/tmp/.X{num}-lock")
        if lock.exists():
            try:
                os.kill(int(lock.read_text(encoding="utf-8").strip()), 0)
                return                                   # a display already there
            except (OSError, ValueError):
                lock.unlink()
        self.proc = subprocess.Popen(["Xvfb", f":{num}", "-screen", "0", "1280x720x24", "-nolisten", "tcp"],
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        time.sleep(1.5)

    def stop(self):
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()


class Game:
    """One player's game: its folder, its account, its display, and each launch's logs under out/<role>-<n>/."""

    def __init__(self, ctx, role, mcdir, game_dir, account):
        self.ctx, self.role, self.mcdir, self.dir, self.acc = ctx, role, pathlib.Path(mcdir), pathlib.Path(game_dir), account
        self.display = DISPLAYS[role]
        self.proc, self.n, self.outdir, self.argfile = None, 0, None, None

    @property
    def log(self):
        return self.dir / "logs" / "latest.log"

    def text(self):
        return read(self.log) + "\n" + read(self.outdir / "stdout.log") if self.outdir else ""

    def mark(self):
        """Where each of the game's two logs ends now; since(mark) is what both gained after it."""
        return (len(read(self.log)), len(read(self.outdir / "stdout.log")) if self.outdir else 0)

    def since(self, mark):
        if not self.outdir:
            return ""
        return read(self.log)[mark[0]:] + "\n" + read(self.outdir / "stdout.log")[mark[1]:]

    def launch(self, props=None, extra=(), env_extra=None):
        self.stop()
        self.n += 1
        self.outdir = self.ctx.out / f"{self.role}-{self.n}"
        self.outdir.mkdir(parents=True, exist_ok=True)
        for f in (self.dir / "logs" / "latest.log", self.dir / "logs" / "debug.log"):
            if f.exists():
                f.unlink()
        argv, missing = RI.build_launch(self.mcdir, self.ctx.vid, self.dir, self.ctx.plat,
                                        props=dict(self.ctx.game_props(), **(props or {})), xmx="2G",
                                        username=self.acc["name"])
        if missing:
            raise SystemExit(f"{self.role}: missing libraries, e.g. {missing[0]}")
        token = self.acc.get("token")
        for i, a in enumerate(argv[:-1]):
            if a == "--uuid":
                argv[i + 1] = self.acc["uuid"]
            elif a == "--accessToken":
                argv[i + 1] = token or "0"
            elif a == "--userType":
                # a Microsoft account, as every player's: Moddy Friends' lobby and join rule act for those only
                argv[i + 1] = "msa"
        argv += list(extra)
        secrets = [token] if token else []
        if token:
            # the token goes through a mode-600 argument file, never the command line: `java @FILE`
            main = next(i for i, a in enumerate(argv) if not a.startswith("-") and i > 0 and not argv[i - 1] in ("-cp", "-classpath", "-p", "--module-path", "--add-modules", "--add-opens", "--add-exports"))
            self.argfile = CR.write_argfile(self.ctx.work / "argfiles" / f"{self.role}-{self.n}.args", argv[main:])
            argv = argv[:main] + ["@" + str(self.argfile)]
        (self.outdir / "command.txt").write_text(" ".join(CR.redact(argv, secrets)), encoding="utf-8")
        (self.dir / "natives").mkdir(exist_ok=True)
        # SDL_VIDEO_FORCE_EGL: 26.3's window is SDL3, which asks for an sRGB-capable framebuffer; no GLX visual of Xvfb +
        # Mesa has one, so the context is made through EGL on the same display (needs libegl1, libegl-mesa0). GLFW-era
        # versions never read it.
        env = dict(os.environ, DISPLAY=f":{self.display}", LIBGL_ALWAYS_SOFTWARE="1", SDL_VIDEO_FORCE_EGL="1",
                   XDG_DATA_HOME=str(self.ctx.work / "xdg" / XDG_DIRS[self.role]))
        env.update(self.ctx.audio_env(self.role))
        env.update(env_extra or {})
        self.proc = subprocess.Popen(argv, cwd=str(self.dir), stdout=open(self.outdir / "stdout.log", "wb"),
                                     stderr=subprocess.STDOUT, env=env, start_new_session=True)
        if self.argfile:
            threading.Timer(20, CR.delete_argfile, args=(self.argfile,)).start()
        return self.proc

    def alive(self):
        return self.proc is not None and self.proc.poll() is None

    def stop(self):
        if self.alive():
            try:
                os.killpg(self.proc.pid, signal.SIGTERM)
                self.proc.wait(30)
            except Exception:
                try:
                    os.killpg(self.proc.pid, signal.SIGKILL)
                except Exception:
                    pass
        if self.argfile:
            CR.delete_argfile(self.argfile)
        if self.outdir and self.log.is_file():
            shutil.copyfile(self.log, self.outdir / "latest.log")

    def shot(self, name):
        d = self.ctx.out / "shots"
        d.mkdir(parents=True, exist_ok=True)
        dest = d / f"{int(time.time() - self.ctx.t0):05d}-{self.role}-{name}.png"
        subprocess.run(["import", "-display", f":{self.display}", "-window", "root", str(dest)],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
        return dest

    def key(self, *keys):
        env = dict(os.environ, DISPLAY=f":{self.display}")
        for k in keys:
            subprocess.run(["xdotool", "key", k], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            time.sleep(0.4)

    def click(self, x, y):
        env = dict(os.environ, DISPLAY=f":{self.display}")
        subprocess.run(["xdotool", "mousemove", str(x), str(y), "sleep", "0.3", "click", "1"], env=env,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def type_chat(self, text):
        env = dict(os.environ, DISPLAY=f":{self.display}")
        self.key("t")
        time.sleep(1.0)
        subprocess.run(["xdotool", "type", "--delay", "60", text], env=env)
        time.sleep(0.5)
        self.key("Return")


# ── the run ─────────────────────────────────────────────────────────────────────────────────────────────────────────
class Ctx:
    def __init__(self, a):
        self.a = a
        self.work = pathlib.Path(a.work).resolve()
        self.out = pathlib.Path(a.out).resolve()
        self.t0 = time.time()
        self.plat = RI.Plat.host()
        self.checks = Checks(self.out, a.mc)
        self.refused_shot = None                    # the last "refused" frame attempt() took
        self.amp_screens = []
        self.standin_url = None
        self.installer_jar = None
        self.lobby_url = None
        self.vid = None
        self.host_mods = []                         # --host-mod: [{"name", "sha256", "size", "ids"}]

    def audio_env(self, role):
        """Each game's own PulseAudio sink and microphone (lan/audio-rig.sh) when --voice is on, else no sound."""
        if not self.a.voice:
            return {"ALSOFT_DRIVERS": "null"}
        rig = "host" if role == "host" else "guest"
        return {"PULSE_SERVER": f"unix:{self.work / 'pulse' / 'native'}", "PULSE_SINK": f"{rig}_out",
                "PULSE_SOURCE": f"{rig}_mic.monitor"}

    def game_props(self):
        p = {}
        if self.standin_url:
            # authlib 7+ (Minecraft 1.21.9 on) reads the hosts only when services, session AND profiles are all set,
            # and otherwise talks to Mojang ("Ignoring hosts properties"); older authlib reads account and auth.
            for k in ("session", "services", "profiles", "account", "auth"):
                p[f"minecraft.api.{k}.host"] = self.standin_url
            # authlib 10 (Minecraft 26.3) finds every service through one discovery document
            p["minecraft.api.discovery.host"] = self.standin_url + "/discovery"
        if self.lobby_url and self.lobby_url != PROD_LOBBY:
            p["moddyfriends.lobbyUrl"] = self.lobby_url
        return p


def accounts(ctx):
    """{role: {"name", "uuid", "token"}} for host, friend and the made-up account."""
    a = ctx.a
    if a.session == "real":
        creds = CR.read(a.credentials)
        acc = {r: {"name": c.name, "uuid": c.uuid, "token": c.token()} for r, c in creds.items()}
        ctx.secrets = [x["token"] for x in acc.values() if x.get("token")]
    else:
        acc = {r: {"name": STUB_NAMES[r], "uuid": SI.real_uuid(STUB_NAMES[r]), "token": None} for r in ("host", "friend")}
    acc["madeup"] = {"name": STUB_NAMES["madeup"], "uuid": SI.offline_uuid(STUB_NAMES["madeup"]), "token": None}
    return acc


def start_services(ctx, acc):
    a = ctx.a
    if a.session == "stub":
        srv, _ = SI.serve([acc["host"]["name"], acc["friend"]["name"]], port=0,
                          log=lambda s: open(ctx.out / "standin.log", "a", encoding="utf-8").write(s + "\n"))
        ctx.standin_url = "http://127.0.0.1:%d" % srv.server_address[1]
    if a.lobby == "local":
        port = free_port()
        env = dict(os.environ, PORT=str(port))
        if ctx.standin_url:
            env["LOBBY_MOJANG_HAS_JOINED"] = ctx.standin_url + "/session/minecraft/hasJoined"
        ctx.lobby_proc = subprocess.Popen([sys.executable, str(ROOT / "lobby" / "lobby.py")], env=env,
                                          stdout=open(ctx.out / "lobby.log", "wb"), stderr=subprocess.STDOUT,
                                          start_new_session=True)
        ctx.lobby_url = "http://127.0.0.1:%d" % port
        for _ in range(50):
            try:
                urllib.request.urlopen(ctx.lobby_url + "/v1/challenge", data=b"{}", timeout=2).read()
                break
            except urllib.error.HTTPError:
                break
            except OSError:
                time.sleep(0.2)
    else:
        ctx.lobby_url = PROD_LOBBY


def free_port():
    import socket
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def lobby_join(ctx, acc):
    """join(server_id) for the lobby's sign-in as `acc`: the stand-in's join, or Mojang's with the account's token."""
    def join(sid):
        if ctx.standin_url:
            url, body = ctx.standin_url + "/session/minecraft/join", {"selectedProfile": acc["uuid"], "serverId": sid}
        else:
            url = "https://sessionserver.mojang.com/session/minecraft/join"
            body = {"accessToken": acc["token"], "selectedProfile": acc["uuid"], "serverId": sid}
        req = urllib.request.Request(url, data=json.dumps(body).encode("utf-8"), method="POST",
                                     headers={"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=10).read()
    return join


def lobby_games(ctx, acc):
    """What the lobby shows `acc` now: [{"host", "name", "address", "port", "mc", "amp"}], or None if it could not ask."""
    try:
        c = LC.LobbyClient(ctx.lobby_url)
        c.sign_in(acc["name"], lobby_join(ctx, acc))
        return c.games()
    except Exception as e:  # noqa: BLE001 - recorded
        print(f"  lobby: {type(e).__name__}", flush=True)
        return None


def installer_jar(a):
    """The installer as players run it: the jar (--installer-jar, else java/build/moddy-friends.jar, built when missing)."""
    jar = pathlib.Path(a.installer_jar) if a.installer_jar else ROOT / "java/build/moddy-friends.jar"
    if not jar.is_file():
        if a.installer_jar:
            raise SystemExit(f"--installer-jar {jar}: no such file")
        subprocess.run([java_exe(), str(ROOT / "java/Build.java"), "jar"], cwd=str(ROOT), check=True)
    return jar


def java_exe():
    home = os.environ.get("JAVA_HOME")
    exe = pathlib.Path(home) / "bin" / "java" if home else None
    return str(exe) if exe and exe.is_file() else (shutil.which("java") or "java")


def run_installer(ctx, args):
    """`java -jar moddy-friends.jar ARGS`, with the stand-in answering Mojang's name check when there is one. -> (exit
    code, its output lines)."""
    extra = ["--mojang-standin", ctx.standin_url] if ctx.standin_url else []
    # the checkout's bundles (F27: the installer otherwise reads the published ones; the bundle under test may not be)
    extra += ["--bundle-dir", str(ROOT / "bundles")]
    try:
        r = subprocess.run([java_exe(), "-jar", str(ctx.installer_jar)] + list(args) + extra, capture_output=True,
                           text=True, encoding="utf-8", errors="replace", stdin=subprocess.DEVNULL, timeout=1800)
        rc, lines = r.returncode, (r.stdout + r.stderr).splitlines()
    except (OSError, subprocess.TimeoutExpired) as e:   # the installer's failure is a check's evidence
        rc, lines = 1, [f"refused: {e}"]
    with open(ctx.out / "installer.log", "a", encoding="utf-8") as f:
        f.write(f"$ moddy-friends.jar {args[0]}\n" + "\n".join(lines) + f"\n(exit {rc})\n\n")
    return rc, lines


def bundle_pins_moddyfriends(b, mc):
    """The bundle installs Moddy Friends for `mc`: enabled (the schema's default is on) and pinned for that version."""
    return (b["mods"].get("moddyfriends") or {}).get("enabled", True) and "moddyfriends" in b["mods"] \
        and "moddyfriends" in (b["versions"].get(mc) or {}).get("mods", {})


def choose_bundle(mc, bid=None, folder=None):
    """Bundle `bid`, or the newest bundle in bundles/ that lists Minecraft `mc` (an interim bundle may list fewer
    versions than the one before it; a ladder rung can be tested before any bundle supports it)."""
    folder = pathlib.Path(folder or ROOT / "bundles")
    found = []
    for p in folder.glob("*.json"):
        d = json.loads(p.read_text(encoding="utf-8"))
        found.append((tuple(int(x) for x in re.findall(r"[0-9]+", d["id"])), d))
    found.sort(key=lambda t: t[0])
    if bid:
        b = next((d for _, d in found if d["id"] == bid), None)
        if b is None:
            raise SystemExit(f"no bundle {bid} in {folder}")
        if mc not in b["versions"]:
            raise SystemExit(f"bundle {bid} does not list Minecraft {mc}")
        return b
    b = next((d for _, d in reversed(found) if mc in d["versions"]), None)
    if b is None:
        raise SystemExit(f"no bundle lists Minecraft {mc}")
    return b


def install(ctx, acc, jar):
    """The installer, as players run it: the host's instance, then the friend's 'Play with' profile on another
    'computer' (its own Minecraft folder). Returns (host dir, friend dir)."""
    a, ck = ctx.a, ctx.checks
    b = choose_bundle(a.mc, a.bundle)
    print(f"  bundle {b['id']}", flush=True)
    v = b["versions"][a.mc]
    ctx.vid = f"neoforge-{v['neoforge']}"
    net = Net()                              # the vendored game install's downloads (the Launcher's first play)
    mc_host, mc_friend = ctx.work / "mc-host", ctx.work / "mc-friend"
    for d in (mc_host, mc_friend):
        if d.exists():
            shutil.rmtree(d)
    if a.seed_minecraft:                     # a local run: Minecraft's own files from a folder that has them
        for sub in ("assets", "libraries", "versions", "runtime"):
            if (pathlib.Path(a.seed_minecraft) / sub).is_dir():
                hardlink_tree(pathlib.Path(a.seed_minecraft) / sub, mc_host / sub)
    # a launcher that has been opened once (the installer refuses a folder without its profiles file)
    for d in (mc_host, mc_friend):
        d.mkdir(parents=True, exist_ok=True)
        (d / "launcher_profiles.json").write_text('{"profiles": {}, "settings": {}, "version": 3}\n', encoding="utf-8")
    # The host's instance: a NeoForge profile in the official launcher's folder, made here with the installer's own
    # `join` (a stand-in invitation from the host to themself); then `host` turns it into the host's instance.
    seed = V.encode({"host": {"name": acc["host"]["name"], "uuid": acc["host"]["uuid"]}, "mc": a.mc,
                     "neo": v["neoforge"], "bundle": b["id"], "moddy": None, "worlds": []})
    t = time.time()
    rc, _ = run_installer(ctx, ["join", seed, "--minecraft-dir", str(mc_host), "--yes"])
    hdir = next((mc_host / "instances").glob("moddy-friends-*"), None) if (mc_host / "instances").is_dir() else None
    if rc != 0 or hdir is None:
        ck.add("install.host", "the installer makes the host's NeoForge instance", False, f"join exit {rc}")
        return None, None
    moddy_args = (["--worlds", ",".join(released_worlds(b, a.mc))] if released_worlds(b, a.mc) else []) \
        if a.with_moddy else ["--no-moddy"]
    rc, lines = run_installer(ctx, ["host", "--instance", str(hdir), "--minecraft-dir", str(mc_host), "--name",
                                         acc["host"]["name"], "--bundle", b["id"], "--yes"] + moddy_args)
    link = next((s.strip() for s in lines if "#i=" in s and not s.strip().startswith("Dry")), None)
    ck.add("install.host", "`host` installs the bundle into the host's instance and prints an invitation", rc == 0 and bool(link),
           f"exit {rc}, {time.time() - t:.0f} s")
    if not link:
        return None, None
    # the Launcher's part on first play: vanilla's libraries and assets, which the installer leaves to it
    t = time.time()
    try:
        PI.ensure_game(net, ctx.plat, mc_host, a.mc, v["neoforge"], False, lambda *x: None, full=True)
    except Exception as e:  # noqa: BLE001 - recorded
        ck.add("install.game-files", "Minecraft's own files (the Launcher's first-play download)", False, str(e)[:200])
        return None, None
    print(f"  Minecraft's libraries and assets (the Launcher's first-play download): {time.time() - t:.0f} s",
          flush=True)
    # the friend's computer: Minecraft's shared files linked from the host's folder (no second download), then `join`
    for sub in ("assets", "libraries", "versions", "runtime"):
        if (mc_host / sub).is_dir():
            hardlink_tree(mc_host / sub, mc_friend / sub)
    if a.friend_bundle:     # the friend installed earlier, from an invitation that named an older bundle
        fb = choose_bundle(a.mc, a.friend_bundle)
        print(f"  the friend installs from bundle {fb['id']} (the host is on {b['id']})", flush=True)
        rc, _ = run_installer(ctx, ["join", V.link(self_invitation(acc["host"], fb, a.mc, a.with_moddy)),
                                    "--minecraft-dir", str(mc_friend), "--yes"])
    else:
        rc, _ = run_installer(ctx, ["join", link, "--minecraft-dir", str(mc_friend), "--yes"])
    fdir = next((mc_friend / "instances").glob("moddy-friends-*"), None) if (mc_friend / "instances").is_dir() else None
    ck.add("install.friend", "`join <link>` makes the friend's \"Play with\" profile", rc == 0 and fdir is not None,
           f"exit {rc}")
    if fdir is None:
        return None, None
    # Moddy Friends: with a jar under test (--moddyfriends, or --break's), that jar, replacing any copy the installer
    # put there; without one, the installer's own copy from the bundle's pin is what runs
    installed = sorted({p.name for d in (hdir, fdir) for p in (d / "mods").glob("moddyfriends*.jar")})
    if jar is not None:
        for d in (hdir, fdir):
            for old in (d / "mods").glob("moddyfriends*.jar"):
                old.unlink()
            shutil.copyfile(jar, d / "mods" / pathlib.Path(jar).name)
        print(f"  Moddy Friends: the jar under test, {pathlib.Path(jar).name}"
              + (f" (replacing the installed {', '.join(installed)})" if installed else ""), flush=True)
    else:
        print(f"  Moddy Friends: the installed {', '.join(installed) or 'NOTHING'} (bundle {b['id']})", flush=True)
    ctx.moddyfriends_jar = jar
    # a player who has started Minecraft before: past the first-start accessibility screen and the multiplayer warning
    for d in (hdir, fdir):
        opts = d / "options.txt"
        if not opts.exists():
            opts.write_text("onboardAccessibility:false\npauseOnLostFocus:false\nnarrator:0\ntutorialStep:none\n"
                            "skipMultiplayerWarning:true\njoinedFirstServer:true\nsoundCategory_master:0.0\n",
                            encoding="utf-8")
    want = {"e4all": "e4all", "voicechat": "voicechat", "automodpack": "automodpack", "moddyfriends": "moddyfriends"}
    for role, d in (("host", hdir), ("friend", fdir)):
        jars = sorted(p.name.lower() for p in (d / "mods").glob("*.jar"))
        missing = [k for k, pre in want.items() if not any(j.startswith(pre) for j in jars)]
        ck.add(f"install.{role}.mods", f"the {role}'s mods/ has e4all, Simple Voice Chat, AutoModpack and Moddy Friends",
               not missing, "missing: " + ", ".join(missing) if missing else ", ".join(jars))
        conf = read(d / "automodpack/client.conf")
        ck.add(f"install.{role}.pinned", f"the {role}'s automodpack/client.conf pins moddyfriends before the first launch",
               bool(re.search(r"pinned-mod-ids\s*[:=]\s*\[[^\]]*\bmoddyfriends\b", conf)), "")
    e4 = read(hdir / "config/e4all/e4all.toml")
    ck.add("install.host.online", "the host's e4all.toml has Online Mode on (offlineMode = false)",
           bool(re.search(r"(?m)^\s*offlineMode\s*=\s*false\s*$", e4)), "")
    # the host's friends list: empty at first, so the friend is refused once and added by the host's [Add as friend]
    ctx.host_friends = ctx.work / "xdg" / XDG_DIRS["host"] / "moddy-friends" / "friends.json"
    if ctx.host_friends.exists():
        ctx.host_friends.unlink()
    return hdir, fdir


# ── the host's scripts ──────────────────────────────────────────────────────────────────────────────────────────────
def env_allows(ctx):
    """The ERROR lines a test machine causes and a player's never does; every other ERROR fails a playtest step."""
    out = [
        # the session stand-in serves no profile-signing keys: authlib logs it and plays on (chat is unsigned)
        "@allow error Failed to request yggdrasil public key",
        # e4all's own voice endpoint needs a native library a CI runner cannot load; Simple Voice Chat is the voice
        "@allow error e4all voice: failed to start voice endpoint",
        # e4all's relay logs a dropped packet when a guest's game is ended under it (the harness stops games)
        "@allow error e4all: packet send via",
        # the stand-in has no chat-signing certificates for a Microsoft account; the game plays on unsigned
        "@allow error (?i)profile key|player certificates|Failed to fetch",
    ]
    if ctx.a.path != "relay":
        out.append("@allow error relay session failed")    # --path lan: e4all's relay is out of reach on purpose
    if not ctx.a.voice:
        # no audio rig (--no-voice): the game has no sound device and no microphone
        out += ["@allow error Failed to start microphone thread", "@allow error Failed to start sound manager",
                "@allow error Error starting SoundSystem", "@allow error Failed to use OpenAL microphone",
                # Simple Voice Chat on 26.3 says it as an uncaught exception in its microphone thread
                "@allow error Uncaught exception in thread MicrophoneThread"]
    return out


def publish_command(ctx):
    """The host's /publish: Allow Commands asked ON (the mod must turn it off for guests), survival, port 25565. Minecraft
    26.3 dropped /publish's game-mode argument (publish [allowCommands] [port])."""
    mc = tuple(int(x) for x in re.findall(r"[0-9]+", ctx.a.mc))
    return "publish true 25565" if mc >= (26, 3) else "publish true survival 25565"


def host_script_a(ctx, acc):
    friend, hexid = acc["friend"]["name"], acc["friend"]["uuid"]
    relay = ctx.a.path == "relay"
    lines = [
        ("@intent the smoke: the host opens to friends; a friend not on the list is refused; the host adds them by "
         "name from Friends; the friend joins" if ctx.a.smoke else
         "@intent tier 1 session A: the host opens to friends; a friend not on the list is refused and added with the "
         "chat command [Add as friend] runs; the friend joins" + ("; then a new session (a new address)" if relay else "")),
        "@world flat seed=1",
        "@continue-on-fail",
    ]
    lines += env_allows(ctx)
    lines += [
        "", "@step open to friends",
        "time set noon", "gamerule doDaylightCycle false", "gamerule doMobSpawning false",
        publish_command(ctx),
        "@wait 2s",
        "", "@step a real account not on the list is refused, and the host is offered [Add as friend]",
        "@expect chat /isn't on your friends list/ within 1000s",
        "@shot add-as-friend",
    ]
    if ctx.a.smoke:
        lines += [
            "", "@step the host adds the friend by name: Play with Friends in the pause menu, the name, Add friend",
            "@wait 3s",
            "@key key.keyboard.escape", "@wait 2s",
            # the harness clicks Moddy Friends' button (top left) by position once this frame is written: from 26.2 the
            # game's own pause menu has a "Friends" button, and releases before #36 labelled ours "Friends" too
            "@shot pause-menu",
            "@expect screen FriendsScreen within 90s", "@wait 1s",
            "@type \"%s\"" % friend,
            "@click button \"Add friend\"",
            "@wait 10s",
            "@shot added-by-name",
            "@click button \"Done\"", "@wait 1s",
            "@key key.keyboard.escape", "@wait 1s",
        ]
    lines += [
        # every poll here ends "run return 1": a bare `execute if ...` that fails prints Minecraft's red "Test failed"
        # in the host's chat once a second while it waits, noise in every screenshot. With `run`, a "not yet" prints
        # nothing and a "yes" returns 1 silently (`return` exists from 1.20.3, so on every version tested).
        "", "@step the friend joins",
        "@repeat 1000 until execute if entity @a[name=%s] run return 1" % friend, "@wait 1s", "@end-repeat",
        "@assert execute if entity @a[name=%s]" % friend,
        "tp %s @s" % friend,
        "@shot friend-in",
        "", "@step the friend leaves",
        "@allow error Exception caught in connection",    # the harness ends the friend's game; it does not quit
        "@repeat 1000 until execute unless entity @a[name=%s] run return 1" % friend, "@wait 1s", "@end-repeat",
    ]
    if relay and not ctx.a.smoke:
        lines += [
            "", "@step a new session: e4all gives a new address",
            "e4all restart",
            "@wait 5s",
            "", "@step the friend joins the new session with the new invite",
            "@repeat 1000 until execute if entity @a[name=%s] run return 1" % friend, "@wait 1s", "@end-repeat",
            "@assert execute if entity @a[name=%s]" % friend,
            "@shot friend-in-again",
            "@allow error Exception caught in connection",
            "@repeat 1000 until execute unless entity @a[name=%s] run return 1" % friend, "@wait 1s", "@end-repeat",
        ]
    return "\n".join(lines) + "\n"


def host_script_b(ctx, acc):
    relay = ctx.a.path == "relay"
    lines = [
        "@intent tier 1 session B: Online Mode forced off (the test-only switch); a made-up account is still refused",
        "@world flat seed=2",
        "@continue-on-fail",
    ]
    lines += env_allows(ctx)
    lines += [
        "", "@step open to friends with Online Mode off",
        publish_command(ctx),
        "@wait 2s",
        "", "@step a made-up account is refused",
        "@expect chat /without a real Minecraft account/ within 900s",
        "@shot madeup-refused",
        "@assert execute unless entity @a[name=%s]" % acc["madeup"]["name"],
    ]
    return "\n".join(lines) + "\n"


def launch_host(ctx, host, script_text, name, props=None):
    sp = ctx.work / f"{name}.playtest"
    sp.write_text(script_text, encoding="utf-8")
    (ctx.out / f"{name}.playtest").write_text(script_text, encoding="utf-8")
    ptout = ctx.out / f"{name}-playtest"
    p = {"smokeharness.boottest": "true", "smokeharness.testmode": "playtest", "smokeharness.playtest": str(sp),
         "smokeharness.playtest.out": str(ptout), "smokeharness.namespaces": "minecraft"}
    p.update(props or {})
    host.launch(props=p)
    return ptout


# Moddy Friends' button on the pause menu: Button bounds (6, 6, 90, 20) in GUI units, on every version.
# the centre of the 110-wide button at (6, 6) (ClientEvents); inside the 90-wide one of releases before #36 too
FRIENDS_BUTTON_GUI = (6 + 55, 6 + 10)


def gui_scale(w, h):
    """Minecraft's automatic GUI scale for a w x h window: the largest that keeps it at least 320 x 240 units."""
    s = 1
    while s < w and s < h and w // (s + 1) >= 320 and h // (s + 1) >= 240:
        s += 1
    return s


def window_point(w, h, gui_xy):
    """A point given in GUI units, in the window's own pixels."""
    s = gui_scale(w, h)
    return gui_xy[0] * s, gui_xy[1] * s


def click_friends_button(game):
    """Click Moddy Friends' Play with Friends button on the game's pause menu, in its window; the point clicked, or None."""
    env = dict(os.environ, DISPLAY=f":{game.display}")

    def search(*how):
        r = subprocess.run(["xdotool", "search", *how], env=env, capture_output=True, text=True, encoding="utf-8")
        return r.stdout.split()
    # the title is "Minecraft* <version>" on GLFW versions; 26.3's SDL3 window was not found by it, so by the game's
    # process next, then any mapped window (the game is the only one on its own Xvfb display)
    pid = str(game.proc.pid) if game.proc else ""
    wids = (search("--onlyvisible", "--name", "Minecraft") or (search("--onlyvisible", "--pid", pid) if pid else [])
            or search("--onlyvisible", "--name", "."))
    best = None
    for wid in wids:
        g = subprocess.run(["xdotool", "getwindowgeometry", "--shell", wid], env=env, capture_output=True, text=True,
                           encoding="utf-8").stdout
        m = dict(re.findall(r"(WIDTH|HEIGHT)=(\d+)", g))
        if m.get("WIDTH") and m.get("HEIGHT"):
            w, h = int(m["WIDTH"]), int(m["HEIGHT"])
            if w < 320 or h < 240:
                continue
            if best is None or w * h > best[1] * best[2]:
                best = (wid, w, h)
    if not best:
        return None
    wid, w, h = best
    x, y = window_point(w, h, FRIENDS_BUTTON_GUI)
    subprocess.run(["xdotool", "mousemove", "--window", wid, str(x), str(y), "sleep", "0.3", "click", "1"], env=env,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return (x, y, w, h)


def friends_clicker(host, ptout, timeout=1500):
    """The smoke: once the host's script has opened the pause menu (its pause-menu frame), click Friends as a player does."""
    if wait_for(lambda: list(pathlib.Path(ptout).glob("*-pause-menu.png")), timeout, every=1):
        time.sleep(1.5)
        where = click_friends_button(host)
        print(f"  the host clicks Friends at {where}" if where else "  no game window to click Friends in", flush=True)


def wait_for(fn, timeout, every=1.0):
    end = time.time() + timeout
    while time.time() < end:
        v = fn()
        if v:
            return v
        time.sleep(every)
    return None


def host_ready(ctx, host):
    """Wait until the host's world is open to friends. -> True, or False (the host's game ended or timed out)."""
    def ready():
        t = host.text()
        if not host.alive() or "SMOKEHARNESS_BOOT_TEST: FAIL" in t:
            return "dead"
        if ctx.a.path == "relay":
            return "ok" if "moddyfriends: invite ready" in t else None
        return "ok" if re.search(r"Started serving on \d+", t) else None
    return wait_for(ready, 600) == "ok"


def session_domains(host_log):
    """The addresses e4all gave the host, oldest first: its chat line "World hosted! Domain: NAME.REGION.e4mc.link".
    Only that line: e4all also logs the bare relay host (REGION.e4mc.link), which is no game's address."""
    return re.findall(r"Domain: ([a-z0-9-]+(?:\.[a-z0-9-]+)+\.e4mc\.link)\b", host_log)


def current_invite(ctx, host, after=None, timeout=180):
    """What the host sends a friend: `address#amp1=<fingerprint>`. (relay) the newest e4all address in the host's
    chat (e4all's own line; Moddy Friends logs none, F20), other than `after`; (lan) 127.0.0.1:25565. The fingerprint
    is AutoModpack's certificate's, read from the host's folder: what Moddy Friends' [Copy invite] carries."""
    if ctx.a.path == "lan":
        addr = "127.0.0.1:25565"
    else:
        def newest():
            m = session_domains(host.text())
            return m[-1] if m and m[-1] != after else None
        addr = wait_for(newest, timeout)
        if not addr:
            return None
    fp = amp_fingerprint(host.dir)
    return addr + (f"#amp1={fp}" if fp else "")


# ── a friend's attempt ──────────────────────────────────────────────────────────────────────────────────────────────
# AutoModpack's first-join screens, at 1280x720 (the game's window is 854x480, centred): read off screenshots of
# AutoModpack 5.0.0-rc.7. The review screen: tick "I understand the risk and trust this server", then Download (its
# "Keep existing mod files" box is left as a friend would leave it). The restart screen: "Yes, close the game".
# The review screen logs nothing when it opens, so it is recognised by its pixels: Download's face at AMP_BUTTON_FACE
# (grey when live, dark while the risk box is unticked) and a checkbox at (253, 517) ("Keep N existing mod files", or
# the risk box below it when a file was not found on Modrinth or CurseForge, which also puts the Keep box at (253, 443)).
# The risk box is locked for a ten-second read countdown after the screen opens (a click before then does nothing), so
# the harness waits it out, ticks the box, and presses Download only once a frame shows Download live.
# A later join to a host whose pack changed (a mod added or removed) shows "Review update" instead: Back, Review files
# and Update, Update where Download is (live grey), and no checkbox; its log line is AMP_UPDATE, not AMP_SCAN.
AMP_SCAN = "scanning existing mods before the review screen"
AMP_UPDATE = "Modpack update required"
AMP_RESTART = "asking the player to restart"
AMP_RISK_BOX, AMP_DOWNLOAD, AMP_CLOSE = (253, 517), (846, 563), (795, 563)
AMP_BUTTON_FACE = (760, 563)
AMP_UPDATE_BACK, AMP_BUTTON_GAP = (430, 563), (533, 563)
GREY_BUTTON, CHECKBOX = (111, 111, 111), ((44, 44, 44), (51, 51, 51))
DISABLED_BUTTON = (44, 44, 44)          # Download's face while the risk box is unticked
AMP_RISK_READ_S = 10                    # AutoModpack's read countdown before the risk box can be ticked


def pixel(png, x, y):
    """(r, g, b) at x, y of a screenshot (ImageMagick), or None."""
    r = subprocess.run(["convert", str(png), "-format", "%%[pixel:p{%d,%d}]" % (x, y), "info:"],
                       capture_output=True, text=True, encoding="utf-8")
    m = re.search(r"\((\d+),(\d+),(\d+)", r.stdout)
    return tuple(int(v) for v in m.groups()) if m else None


def amp_review_layout(png, px=pixel):
    """None (not AutoModpack's review screen), "plain" (every file found: Download is live) or "risk" (a file was not
    found: the risk box must be ticked first, and until it is Download is disabled)."""
    if not near(px(png, *AMP_BUTTON_FACE), (GREY_BUTTON, DISABLED_BUTTON)) or not checkbox_at(png, AMP_RISK_BOX[1], px):
        return None
    return "risk" if checkbox_at(png, 443, px) else "plain"


def amp_update_layout(png, px=pixel):
    """AutoModpack's "Review update" screen (a pack that changed since the last join): Update live where Download is,
    no checkbox in the row where the first-install screens always have one, Back's face at AMP_UPDATE_BACK and the gap
    between Back and Review files at AMP_BUTTON_GAP (AutoModpack's "Preparing update" wait screen has one wide grey
    Cancel there instead, and no Back)."""
    return (near(px(png, *AMP_BUTTON_FACE), (GREY_BUTTON,)) and not checkbox_at(png, AMP_RISK_BOX[1], px)
            and near(px(png, *AMP_UPDATE_BACK), (GREY_BUTTON,), tol=8) and not near(px(png, *AMP_BUTTON_GAP), (GREY_BUTTON,), tol=8))


def download_live(png, px=pixel):
    """AutoModpack's Download button is live (its grey face), not disabled."""
    return near(px(png, *AMP_BUTTON_FACE), (GREY_BUTTON,))


def checkbox_at(png, y, px=pixel):
    """AutoModpack's (unticked) checkbox in the row at y: its black edge at x=237 and its grey face at x=253 (the panel
    behind it is the blurred world, never both)."""
    return near(px(png, 237, y), ((6, 6, 6),)) and near(px(png, AMP_RISK_BOX[0], y), CHECKBOX)


def tick_risk_box(guest, label, tries=4):
    """The risk screen: wait out AutoModpack's read countdown, tick "I understand the risk and trust this server", and
    check on a frame that Download went live; a click that did not take is tried again (a click on a ticked box would
    untick it, so only while Download is still disabled). -> (ticked, the frame that shows it)."""
    time.sleep(AMP_RISK_READ_S + 2)
    png = None
    for i in range(tries):
        guest.click(*AMP_RISK_BOX)
        time.sleep(1.5)
        png = guest.shot(f"{label}-amp-risk-ticked-{i + 1}")
        if download_live(png):
            return True, png
        time.sleep(2)
    return False, png


def near(rgb, colours, tol=4):
    """rgb within tol of one of colours (a button's texture varies by a step or two)."""
    return rgb is not None and any(all(abs(a - b) <= tol for a, b in zip(rgb, c)) for c in colours)


def attempt(ctx, guest, host, address, timeout=420, label="join"):
    """Launch `guest` joining `address`; press through AutoModpack's screens as a friend does (the risk box, Download,
    or Update on a pack that changed; then "Yes, close the game"); watch both logs. -> "joined" | "refused" | "exited" | "timeout". The game is
    left running when joined or refused; the caller stops it. Every AutoModpack screen met is listed in
    ctx.amp_screens."""
    name = guest.acc["name"]
    hstart = host.mark()
    guest.launch(extra=["--quickPlayMultiplayer", address])
    t0, last_shot, done = time.time(), 0, set()
    while time.time() - t0 < timeout:
        h = host.since(hstart)
        g = guest.text()
        if re.search(re.escape(name) + r" joined the game", h):
            # long enough for the world to draw: at 3 s a real session often still showed "Loading terrain..."
            # (tier 2, 2026-12-05), so the frame proved nothing and differed from run to run
            time.sleep(8)
            guest.shot(f"{label}-joined")
            return "joined"
        if refused_in(h, name):
            time.sleep(2)
            ctx.refused_shot = guest.shot(f"{label}-refused")
            return "refused"
        if not guest.alive():
            if AMP_RESTART not in g:
                evidence(f"{label}: the friend's game ended", g)
            return "exited"
        if AMP_SCAN in g and "review" not in done and AMP_RESTART not in g:
            png = guest.shot(f"{label}-amp-wait")
            layout = amp_review_layout(png)
            if layout:
                done.add("review")
                time.sleep(2)
                guest.shot(f"{label}-amp-review-{layout}")
                ctx.amp_screens.append(f"{label}: review ({layout})")
                ticked = True
                if layout == "risk":
                    ticked, frame = tick_risk_box(guest, label)
                    ctx.amp_screens.append(f"{label}: risk box " + ("ticked, Download live" if ticked else
                                                                    "would not tick, Download still disabled")
                                           + f" ({pathlib.Path(frame).name if frame else 'no frame'})")
                if ticked:
                    guest.click(*AMP_DOWNLOAD)
                    time.sleep(1.5)
            else:
                png.unlink()
        if AMP_UPDATE in g and "update" not in done and "review" not in done and AMP_RESTART not in g:
            png = guest.shot(f"{label}-amp-wait")
            if amp_update_layout(png):
                done.add("update")
                time.sleep(2)
                guest.shot(f"{label}-amp-review-update")
                ctx.amp_screens.append(f"{label}: review update")
                guest.click(*AMP_DOWNLOAD)          # Update is where Download is
                time.sleep(1.5)
            else:
                png.unlink()
        if AMP_RESTART in g and "restart" not in done:
            done.add("restart")
            time.sleep(3)
            guest.shot(f"{label}-amp-restart")
            ctx.amp_screens.append(f"{label}: restart")
            guest.click(*AMP_CLOSE)
        if time.time() - last_shot > 20:
            last_shot = time.time()
            guest.shot(f"{label}-{int(time.time() - t0):03d}s")
        time.sleep(1)
    guest.shot(f"{label}-timeout")
    evidence(f"{label}: the friend's log", guest.text())
    evidence(f"{label}: the host's log", host.since(hstart))
    return "timeout"


def run(a):
    ctx = Ctx(a)
    if ctx.out.exists():
        shutil.rmtree(ctx.out)
    ctx.out.mkdir(parents=True, exist_ok=True)
    ctx.work.mkdir(parents=True, exist_ok=True)
    ck = ctx.checks
    acc = accounts(ctx)
    result = {"mc": a.mc, "session": a.session, "lobby": a.lobby, "path": a.path, "control": a.break_ or None,
              "mode": "smoke" if a.smoke else "host-mod" if a.host_mod else "friend-bundle" if a.friend_bundle else "full"}
    displays, games = [], []
    try:
        jar = pathlib.Path(a.moddyfriends).resolve() if a.moddyfriends else None
        if a.break_ == "join-rule":
            jar = break_join_rule(pathlib.Path(a.mod_src) if a.mod_src else ROOT / "mod", ctx.work)
            print(f"NEGATIVE CONTROL: the join rule is OFF in {jar.name}", flush=True)
        if jar is not None and not jar.is_file():
            raise SystemExit(f"--moddyfriends {jar}: no such file")
        ctx.installer_jar = installer_jar(a)
        b = choose_bundle(a.mc, a.bundle)
        if jar is None and not bundle_pins_moddyfriends(b, a.mc):
            raise SystemExit(f"bundle {b['id']} installs no Moddy Friends for {a.mc}: give --moddyfriends JAR")
        result["bundle"] = b["id"]
        result["moddyfriends_jar"] = ({"name": jar.name, "sha256": sha256(jar), "source": "under test"} if jar
                                      else {"source": f"installed from bundle {b['id']}"})
        start_services(ctx, acc)
        hdir, fdir = install(ctx, acc, jar)
        if hdir is None:
            return finish(ctx, result)
        for src in a.host_mod or ():
            src = pathlib.Path(src).resolve()
            shutil.copyfile(src, hdir / "mods" / src.name)
            ctx.host_mods.append({"name": src.name, "sha256": sha256(src), "size": src.stat().st_size,
                                  "ids": jar_mod_ids(src)})
            print(f"  host mod {src.name} ({', '.join(ctx.host_mods[-1]['ids']) or 'no mod id'}) in the host's mods/",
                  flush=True)
        result["host_mods"] = ctx.host_mods
        carrier = fetch_carrier(a.mc, ctx.work / "carrier" / f"gatec-carrier-{a.mc}.jar")
        shutil.copyfile(carrier, hdir / "mods" / carrier.name)
        exclude_from_pack(hdir, "mods/gatec-carrier*.jar")
        mdir = fdir.parent / "madeup"            # the made-up account's game: the friend's install, copied
        if mdir.exists():
            shutil.rmtree(mdir)
        displays = [Xvfb(n) for n in DISPLAYS.values()]
        if a.voice:
            audio_rig(ctx, "up")
            for role, d in (("host", hdir), ("guest", fdir)):
                shutil.copytree(LAN / "voice" / role, d, dirs_exist_ok=True)
        host = Game(ctx, "host", ctx.work / "mc-host", hdir, acc["host"])
        friend = Game(ctx, "friend", ctx.work / "mc-friend", fdir, acc["friend"])
        games = [host, friend]
        mods_before = sorted(p.name for p in (fdir / "mods").glob("*.jar"))
        if a.host_mod:
            host_mod_session(ctx, acc, host, friend)
        elif a.friend_bundle:
            result["friend_bundle"] = a.friend_bundle
            friend_bundle_session(ctx, acc, host, friend, result)
        else:
            session_a(ctx, acc, host, friend, mods_before)
        if not a.smoke and not a.host_mod and not a.friend_bundle:
            madeup = Game(ctx, "madeup", ctx.work / "mc-friend", mdir, acc["madeup"])
            shutil.copytree(fdir, mdir, ignore=shutil.ignore_patterns("logs", "crash-reports"))
            games.append(madeup)
            session_b(ctx, acc, host, madeup)
        log_rule(ctx, acc, games)
        quiet_chat(ctx)
    except (Exception, SystemExit) as e:  # noqa: BLE001 - a harness fault is a red check, never a missing result
        import traceback
        (ctx.out / "harness-error.txt").write_text(traceback.format_exc(), encoding="utf-8")
        ctx.checks.add("harness.ran", "the harness ran to the end", False, f"{type(e).__name__}: {e}"[:300])
    finally:
        for g in games:
            g.stop()
        for d in displays:
            d.stop()
        if a.voice:
            audio_rig(ctx, "down")
        if getattr(ctx, "lobby_proc", None):
            ctx.lobby_proc.terminate()
    return finish(ctx, result)


def session_a(ctx, acc, host, friend, mods_before):
    ck, relay = ctx.checks, ctx.a.path == "relay"
    skip_relay = None if relay else "needs e4all's relay (--path lan)"
    ptout = launch_host(ctx, host, host_script_a(ctx, acc), "session-a")
    up = host_ready(ctx, host)
    t = host.text()
    ck.add("host.opens", "the host opens the world to friends" + (" and e4all gives it an address" if relay else ""),
           up, "" if up else "the host's world never opened (see host-1/latest.log)")
    if not up:
        return
    smoke = ctx.a.smoke
    if not smoke:
        ck.add("host.online", "Online Mode is on when the world opens", "e4all Online Mode: ON" in t, "")
        ck.add("host.no-guest-commands", "opening to LAN turns Allow Commands off for guests",
               "Allow Commands forced OFF for guests" in t, "")
    if relay:
        if not smoke:
            ready = re.search(r"moddyfriends: invite ready(.*)", t)
            ck.add("host.amp", "AutoModpack follows the session's address (the invite carries its fingerprint)",
                   bool(ready) and "AutoModpack:" not in ready.group(1), ready.group(0) if ready else "")
        g = lobby_games(ctx, acc["friend"])
        ck.add("lobby.not-yet", "the lobby shows the host's game to no one off its friends list",
               g is not None and not any(x.get("name") == acc["host"]["name"] for x in g), f"games: {len(g or [])}")
    else:
        ck.add("host.amp", "AutoModpack follows the session's address", False, skip=skip_relay)
        ck.add("lobby.not-yet", "the lobby shows the host's game to no one off its friends list", False, skip=skip_relay)
    # the friend's first try: AutoModpack's sync first (it runs before the join rule), then the refusal
    address = current_invite(ctx, host)
    if not address:
        ck.add("join.refused-not-friend", "a real account not on the list is refused", False, "no address to join")
        host.stop()
        return
    print(f"  the friend joins {redact_address(address)}", flush=True)
    if smoke:
        threading.Thread(target=friends_clicker, args=(host, ptout), daemon=True).start()
    outcome, tries = None, 0
    while tries < 3:
        tries += 1
        outcome = attempt(ctx, friend, host, address, label=f"first-{tries}")
        if outcome != "exited":
            break
        print("  the friend's game closed itself (AutoModpack's restart after its sync): starting it again", flush=True)
    friend_log = "\n".join(read(p) for p in sorted(ctx.out.glob("friend-*/latest.log")))
    h = host.text()
    ck.add("join.refused-not-friend", "a real account not on the list is refused with \"You can't join this game.\"",
           outcome == "refused", f"outcome {outcome}")
    message_check(ctx, "join.refused-message-shown", "the refused friend's own screen says \"You can't join this game.\"",
                  outcome)
    ck.add("join.add-as-friend", "the host is offered [Add as friend]",
           bool(re.search(r"isn't on your friends list.*\[Add as friend\]", h)), "")
    friend.stop()
    if smoke:
        # the host's script adds the friend by name (Friends in the pause menu, Add friend): the game's own name lookup.
        # Its Friends button is clicked by the thread started before the friend's first try (friends_clicker).
        added = wait_for(lambda: acc["friend"]["uuid"] in read(ctx.host_friends), 120, every=2)
        h = host.text()
        found = "moddyfriends: looked up a name: FOUND" in h and "moddyfriends: added a friend by name" in h
        ck.add("join.add-by-name", "Friends > Add friend finds the friend by name and puts them on the friends list",
               bool(added) and found, f"on the list: {bool(added)}, lookup FOUND and added: {found}")
    else:
        # the host adds the friend: the command [Add as friend] runs, typed into the host's chat
        host.type_chat(f"/moddyfriends add {acc['friend']['uuid']}")
        added = wait_for(lambda: acc["friend"]["uuid"] in read(ctx.host_friends), 20)
        host.shot("added")
        ck.add("join.add-works", "[Add as friend]'s command puts the friend on the host's friends list", bool(added), "")
    if relay:
        g = wait_for(lambda: [x for x in (lobby_games(ctx, acc["friend"]) or []) if x.get("name") == acc["host"]["name"]],
                     150, every=10)
        same = bool(g) and g[0].get("address") == address.split("#")[0] and g[0].get("mc") == ctx.a.mc \
            and address.endswith("#amp1=" + str(g[0].get("amp")))
        ck.add("lobby.advertised", "once added, the friend's lobby shows the host's game: its address, version and "
               "AutoModpack fingerprint, the same as the invite", same, f"{len(g or [])} game(s)")
        if not same:
            evidence("lobby: the host's log", host.text(), r"moddyfriends: (lobby|invite)|Hosting|advertis")
            evidence("lobby: the lobby's log", read(ctx.out / "lobby.log"), r".")
    else:
        ck.add("lobby.advertised", "once added, the friend's lobby shows the host's game", False, skip=skip_relay)
    time.sleep(5)
    outcome = attempt(ctx, friend, host, address, label="added")
    ck.add("join.friend", "a friend on the list joins", outcome == "joined", f"outcome {outcome}")
    if outcome == "joined" and smoke:
        time.sleep(5)
        friend.stop()
    elif outcome == "joined":
        time.sleep(5)
        g = friend.text()
        jars = sorted(p.name for p in (friend.dir / "mods").glob("*.jar"))
        ours = [j for j in jars if j.lower().startswith("moddyfriends")]
        ck.add("amp.one-moddyfriends", "the friend's mods/ has exactly one Moddy Friends jar", len(ours) == 1, ", ".join(ours))
        gone = [j for j in mods_before if j not in jars]
        loaded = set(RI.loaded_mods(g)) | set(re.findall(r"\bmod/([a-z0-9_]+)", g))
        lost = [m for m in ("e4all", "voicechat", "moddyfriends") if m not in loaded]
        ck.add("amp.mods-kept", "after AutoModpack's sync the friend's game still loads e4all, Simple Voice Chat and "
               "Moddy Friends (a jar AutoModpack moved out of mods/ is listed)", not lost,
               ("not loaded: " + ", ".join(lost) + "; ") * bool(lost) + ("moved out of mods/ by AutoModpack (its pack "
               "carries them): " + ", ".join(gone) if gone else "mods/ unchanged"))
        m = re.findall(r"Third-party sources ready \((\d+) of (\d+) files matched\)", friend_log)
        # two witnesses: AutoModpack's log line when it looked files up, and the review screen's layout (a "not found"
        # file puts the red warning and its risk box on the screen; amp_review_layout tells the two apart)
        reviews = [x for x in ctx.amp_screens if ": review (" in x]
        ok = bool(m or reviews) and all(x == y for x, y in m) and not any("(risk)" in x for x in reviews)
        ck.add("amp.no-not-found", "the first sync finds every pack file on Modrinth or CurseForge (no red \"not found\" "
               "warning)", ok, "; ".join([f"{x} of {y} matched" for x, y in m] + reviews)
               or "AutoModpack's review was not seen")
        if ctx.a.voice:
            voice_checks(ctx)
        # a guest has no commands: /e4all offlinemode is refused
        hpos = host.mark()
        friend.type_chat("/e4all offlinemode")
        time.sleep(4)
        friend.shot("offlinemode")
        g2 = friend.text()
        h2 = host.since(hpos)
        refused = bool(re.search(r"(?i)\[CHAT\].*(unknown or incomplete command|online mode always stays on|"
                                 r"you do not have permission)", g2))
        ck.add("guest.no-commands", "a guest's /e4all offlinemode is refused (guests have no commands)",
               refused and "turned it back on" not in h2 and "Online Mode was OFF" not in h2, "")
        friend.stop()
    # the next session: a new address, and the friend straight in with the new invite (no Refuse/Allow screen)
    if smoke:
        pass
    elif relay and outcome == "joined":
        new = current_invite(ctx, host, after=address.split("#")[0])
        ck.add("session.new-address", "the host's next session has a new address", bool(new) and new != address,
               "")
        if new:
            outcome = attempt(ctx, friend, host, new, timeout=240, label="next-session")
            ck.add("session.straight-in", "with the new invite the friend is let straight in (no Refuse/Allow screen)",
                   outcome == "joined", f"outcome {outcome}")
            friend.stop()
    else:
        for cid, title in (("session.new-address", "the host's next session has a new address"),
                           ("session.straight-in", "with the new invite the friend is let straight in")):
            ck.add(cid, title, False, skip=skip_relay if not relay else "the friend never joined")
    friend.stop()                                   # the script's last step waits for the friend to leave
    res = wait_for(lambda: pt_finished(ptout) or not host.alive(), 240)
    ck.add("host.playtest-a", "the host's playtest for session A passed", "SMOKEHARNESS_BOOT_TEST: PASS" in host.text(),
           pt_summary(ptout))
    host.stop()


def host_mod_script(ctx, acc, part, run="--host-mod"):
    friend = acc["friend"]["name"]
    lines = [f"@intent {run}, part {part}: open to friends; the friend comes (AutoModpack's sync first) and goes",
             "@world flat seed=%d" % (3 + part), "@continue-on-fail"] + env_allows(ctx) + [
        "", "@step open to friends", "time set noon", "gamerule doDaylightCycle false", "gamerule doMobSpawning false",
        publish_command(ctx), "@wait 2s",
        "", "@step the friend joins",
        "@repeat 1000 until execute if entity @a[name=%s] run return 1" % friend, "@wait 1s", "@end-repeat",
        "@shot friend-in",
        "", "@step the friend leaves",
        "@allow error Exception caught in connection",
        "@repeat 1000 until execute unless entity @a[name=%s] run return 1" % friend, "@wait 1s", "@end-repeat"]
    return "\n".join(lines) + "\n"


def join_through_sync(ctx, friend, host, address, label, tries=3):
    """The friend joins as a friend does: AutoModpack's sync closes the game, the friend starts it again. -> outcomes."""
    outs = []
    for i in range(tries):
        o = attempt(ctx, friend, host, address, timeout=300, label=f"{label}-{i + 1}")
        outs.append(o)
        if o != "exited" or any("would not tick" in x for x in ctx.amp_screens):
            break
    return outs


def friend_on_list(ctx, acc):
    """The friend on the host's list before the host starts (FriendsFile's format; the game's /moddyfriends add takes
    only someone who just tried to join, and the refusal is the full run's to test)."""
    ctx.host_friends.parent.mkdir(parents=True, exist_ok=True)
    ctx.host_friends.write_text(json.dumps({"schema": 1, "friends": [
        {"uuid": acc["friend"]["uuid"].replace("-", "").lower(), "name": acc["friend"]["name"], "added": ""}]}),
        encoding="utf-8")


def own_versions(game_dir, jars):
    """{mod id: version} of the Moddy and Worlds jars in `game_dir`'s own mods/ (moddy_jars' rows), in
    loaded_versions' form: a jar's own version may carry a "+mc..." build suffix the log leaves off ("1.0.23+mc1.21.8"
    loads as "1.0.23")."""
    mods = pathlib.Path(game_dir) / "mods"
    return loaded_versions("\n".join(f"| {i} | {v.split('+')[0]} |" for where, n, v, _ in jars if where == f"game/mods/{n}"
                                     for i in jar_mod_ids(mods / n)))


def friend_bundle_session(ctx, acc, host, friend, result):
    """--friend-bundle: a friend installed from an older bundle joins a host on a newer one, then plays alone. F29: the
    host's AutoModpack carries no Moddy or Worlds, so the friend plays with its own versions, both joined and alone."""
    ck = ctx.checks
    xdg = ctx.work / "xdg" / XDG_DIRS["friend"]
    result["friend_jars_before"] = moddy_jars(friend.dir, xdg)
    result["host_jars"] = moddy_jars(host.dir)
    own = own_versions(friend.dir, result["friend_jars_before"])
    host_v = own_versions(host.dir, result["host_jars"])
    friend_on_list(ctx, acc)
    launch_host(ctx, host, host_mod_script(ctx, acc, 1, "--friend-bundle"), "friend-bundle-host")
    up = host_ready(ctx, host)
    ck.add("host.opens", "the host, on the newer bundle, opens to friends", up)
    if not up:
        return
    address = current_invite(ctx, host)
    outs = join_through_sync(ctx, friend, host, address or "", "fb-join") if address else ["no address"]
    joined = outs[-1] == "joined"
    if joined:
        friend.shot("fb-join-in-world")
    got = loaded_versions(friend.text())
    dup = [x.strip()[:200] for x in friend.text().splitlines() if DUPLICATE.search(x)]
    seen = [x for x in ctx.amp_screens if x.startswith("fb-join")]
    ck.add("friendbundle.joined", "the friend on the older bundle joins the host after AutoModpack's sync", joined,
           f"friend launches {len(outs)} ({', '.join(outs)}); AutoModpack: {'; '.join(seen) or 'no screen'}")
    ck.add("friendbundle.join-versions", "the friend's game, joined, loaded its OWN Moddy and Worlds versions (the "
           "host's pack carries none, F29)", joined and got == own, f"loaded {got}; its own {own}; the host's {host_v}")
    reviews = [x for x in seen if ": review (" in x]
    ck.add("friendbundle.no-risk-screen", "AutoModpack showed the friend no \"not found\" risk screen (the host's Moddy "
           "and Worlds are not in the pack)", bool(reviews) and not any("(risk)" in x for x in reviews),
           "; ".join(reviews) or "AutoModpack's review was not seen")
    friend.stop()
    wait_for(lambda: not host.alive(), 20)
    host.stop()
    result["friend_jars_after_join"] = moddy_jars(friend.dir, xdg)
    # the friend alone: the same profile, no host, a world of its own (the host's flat world, copied as the friend's)
    saves = sorted((host.dir / "saves").glob("*/level.dat"), key=lambda p: p.stat().st_mtime)
    world = None
    if saves:
        world = "own-world"
        dst = friend.dir / "saves" / world
        if dst.exists():
            shutil.rmtree(dst)
        shutil.copytree(saves[-1].parent, dst, ignore=shutil.ignore_patterns("session.lock"))
    friend.launch(extra=["--quickPlaySingleplayer", world] if world else [])
    solo = wait_for(lambda: "in" if re.search(re.escape(acc["friend"]["name"]) + r" joined the game", friend.text())
                    else "dead" if not friend.alive() else None, 400)
    time.sleep(8)
    friend.shot("fb-solo")
    got_solo = loaded_versions(friend.text())
    dup += [x.strip()[:200] for x in friend.text().splitlines() if DUPLICATE.search(x)]
    ck.add("friendbundle.solo", "the friend's game, started alone, opens a world of its own", solo == "in",
           f"{solo or 'timeout'}; loaded {got_solo}")
    ck.add("friendbundle.solo-versions", "the friend's game, alone, loads its own Moddy and Worlds versions",
           solo == "in" and got_solo == own, f"loaded {got_solo}; its own {own}")
    ck.add("friendbundle.no-duplicate", "no launch of the friend's game hit a duplicate mod id", not dup,
           "; ".join(dup[:5]) or "none")
    result["friend_versions"] = {"join": got, "solo": got_solo, "own": own, "host": host_v}
    friend.stop()
    result["friend_jars_after_solo"] = moddy_jars(friend.dir, xdg)


def host_mod_session(ctx, acc, host, friend):
    """--host-mod: the friend gets the host's mod through AutoModpack, and loses it once the host deletes it."""
    ck, hms = ctx.checks, ctx.host_mods
    # part 1: the host with the mods; the friend already on the host's list
    friend_on_list(ctx, acc)
    launch_host(ctx, host, host_mod_script(ctx, acc, 1), "host-mod-1")
    up = host_ready(ctx, host)
    ck.add("host.opens", "the host, with the host mod(s) in mods/, opens to friends", up)
    if not up:
        return
    address = current_invite(ctx, host)
    outs = join_through_sync(ctx, friend, host, address or "", "hostmod-1") if address else ["no address"]
    seen = [x for x in ctx.amp_screens if x.startswith("hostmod-1")]
    for hm in hms:
        loaded = {i: mod_loaded(friend, i) for i in hm["ids"]} if outs[-1] == "joined" else {}
        cps = player_copies(ctx, friend, hm)
        ck.add("hostmod.synced", f"the friend gets the host's {hm['name']}: its game loads it and has its exact bytes",
               outs[-1] == "joined" and bool(loaded) and all(loaded.values()) and bool(cps),
               f"friend launches {len(outs)} ({', '.join(outs)}); loaded: {loaded}; same sha256 at {cps or 'nowhere'}; "
               f"AutoModpack: {'; '.join(seen) or 'no screen'}")
    if outs[-1] == "joined":
        friend.shot("hostmod-1-in-world")
    friend.stop()
    old = (address or "").split("#")[0]
    wait_for(lambda: not host.alive(), 20)
    host.stop()
    # part 2: the host closes the game, deletes the mods, starts again (AutoModpack makes its pack at each start)
    for hm in hms:
        (host.dir / "mods" / hm["name"]).unlink()
    n = len(ctx.amp_screens)
    launch_host(ctx, host, host_mod_script(ctx, acc, 2), "host-mod-2")
    up = host_ready(ctx, host)
    address = current_invite(ctx, host, after=old) if up else None
    outs = join_through_sync(ctx, friend, host, address, "hostmod-2") if address else ["the host did not open"]
    for hm in hms:
        loaded = {i: mod_loaded(friend, i) for i in hm["ids"]} if outs[-1] == "joined" else {}
        cps = player_copies(ctx, friend, hm)
        # AutoModpack keeps every file it replaced or removed in its shared store (data/, "the instance timeline"), so
        # a player can roll back; only a copy in the game's folder is one the game can load
        in_game = [c for c in cps if c.startswith("game/")]
        ck.add("hostmod.removed", f"once the host deletes {hm['name']}, the friend's next join no longer loads it and "
               "keeps no copy in its game folder", outs[-1] == "joined" and not any(loaded.values()) and not in_game,
               f"friend launches {len(outs)} ({', '.join(outs)}); still loaded: {[i for i, v in loaded.items() if v]}; "
               f"copies in the game folder: {in_game or 'none'}; kept in AutoModpack's store: "
               f"{[c for c in cps if not c.startswith('game/')] or 'none'}; "
               f"AutoModpack: {'; '.join(ctx.amp_screens[n:]) or 'no screen'}")
    if outs[-1] == "joined":
        friend.shot("hostmod-2-in-world")
    friend.stop()
    wait_for(lambda: not host.alive(), 20)
    host.stop()


def evidence(label, text, pattern=r"AutoModpack|moddyfriends|e4all|[Dd]isconnect|Connecting|/ERROR\]", n=15):
    """A red check's last matching log lines, on stdout (the CI log), so a run can be read without its artifact."""
    lines = [x.strip()[:220] for x in text.splitlines() if re.search(pattern, x)]
    print(f"  evidence ({label}):" + "".join("\n    " + x for x in lines[-n:]), flush=True)


def pt_finished(ptout):
    """The carrier rewrites playtest-result.json after every step; "finished" is set once the script has ended."""
    try:
        return bool(json.loads(read(ptout / "playtest-result.json")).get("finished"))
    except ValueError:
        return False


def redact_address(addr):
    return re.sub(r"#amp1=[0-9a-f]{8}[0-9a-f]+", "#amp1=…", addr or "")


def session_b(ctx, acc, host, madeup):
    ck = ctx.checks
    e4 = host.dir / "config/e4all/e4all.toml"
    text = read(e4)
    e4.write_text(re.sub(r"(?m)^(\s*offlineMode\s*=\s*)false", r"\1true", text), encoding="utf-8")
    ptout = launch_host(ctx, host, host_script_b(ctx, acc), "session-b",
                        props={"moddyfriends.testOnlyLeaveOnlineModeAlone": "true"})
    up = host_ready(ctx, host)
    t = host.text()
    lock_off = "TEST ONLY: the Online Mode lock is OFF" in t
    if not up:
        ck.add("join.madeup-refused", "a made-up account is refused, also with Online Mode forced off", False,
               "the host's world never opened")
        host.stop()
        return
    address = current_invite(ctx, host) or ""
    outcome = attempt(ctx, madeup, host, address, timeout=360, label="madeup")
    h = host.text()
    ck.add("join.madeup-refused", "a made-up account is refused, also with Online Mode forced off (test-only switch)",
           lock_off and outcome == "refused" and "without a real Minecraft account" in h,
           f"lock off: {lock_off}, outcome {outcome}")
    message_check(ctx, "join.madeup-message-shown", "the made-up account's own screen says \"You can't join this game.\"",
                  outcome)
    madeup.stop()
    wait_for(lambda: pt_finished(ptout) or not host.alive(), 120)
    ck.add("host.playtest-b", "the host's playtest for session B passed", "SMOKEHARNESS_BOOT_TEST: PASS" in host.text(),
           pt_summary(ptout))
    host.stop()
    e4.write_text(text, encoding="utf-8")


def pt_summary(ptout):
    try:
        d = json.loads(read(ptout / "playtest-result.json"))
    except ValueError:
        return "no playtest-result.json"
    steps = d.get("steps") or []
    bad = [f"{s.get('name')}: {s.get('verdict')} {s.get('detail') or ''}".strip() for s in steps
           if str(s.get("verdict", "")).upper() not in ("PASS",)]
    return f"{len(steps) - len(bad)}/{len(steps)} steps" + (" -- " + "; ".join(bad)[:400] if bad else "")


def log_rule(ctx, acc, games):
    """F20: no line Moddy Friends writes to a game's log names a player, an account id, an address or an invite."""
    words = [acc[r]["name"] for r in acc] + [acc[r]["uuid"] for r in acc]
    words += [str(SI.real_uuid(acc[r]["name"])) for r in ("host", "friend")]
    bad = []
    for p in sorted(ctx.out.glob("*-*/latest.log")):
        for line in read(p).splitlines():
            if "[moddyfriends/]" not in line:
                continue
            low = line.lower()
            hit = [w for w in words if w and w.lower() in low] or re.findall(r"[a-z0-9-]+\.e4mc\.link|#amp1=|\b[0-9a-f]{64}\b", low)
            if hit:
                bad.append(f"{p.parent.name}: {line.strip()[:160]}")
    ck = ctx.checks
    ck.add("log.names-no-one", "Moddy Friends' log lines name no player, account id, address or invite (F20)", not bad,
           bad[0] if bad else "")


def quiet_chat(ctx):
    """The harness's own polls leave nothing in the host's chat: a red "Test failed" there is a poll that prints its
    "not yet" (a bare `execute if ...`), noise in every screenshot of the host."""
    hits = []
    for p in sorted(ctx.out.glob("host-*/latest.log")):
        n = sum(1 for line in read(p).splitlines() if "[CHAT] Test failed" in line)
        if n:
            hits.append(f"{p.parent.name}: {n} line(s)")
    ctx.checks.add("harness.quiet-chat", "the harness's polls print no red \"Test failed\" in the host's chat",
                   not hits, "; ".join(hits))


TAIL_LINES = 300
TOKENISH = [
    (re.compile(r"(--accessToken|--clientId|--xuid)(\s+|=)\S+"), r"\1\2***"),
    (re.compile(r"(?i)(bearer\s+|access_?token[\"'=: ]+|authorization[\"'=: ]+)[A-Za-z0-9._~+/=-]{8,}"), r"\1***"),
    (re.compile(r"eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}(?:\.[A-Za-z0-9_-]+)?"), "***"),   # a JWT
    (re.compile(r"#amp1=[0-9a-f]{8}[0-9a-f]+"), "#amp1=…"),
]


def scrub(text, secrets=()):
    """A log made safe to print: the run's own secrets (tier 2's tokens), anything shaped like a token or a JWT, and an
    invite's AutoModpack fingerprint, each masked. Tier 1 has no real account and no token; this holds either way."""
    for x in secrets:
        if x:
            text = text.replace(x, "***")
    for rx, rep in TOKENISH:
        text = rx.sub(rep, text)
    return text


def log_tails(ctx, n=TAIL_LINES):
    """[(label, its last n lines)] of each log a red run is read from: every game launch's latest.log and stdout
    (e4all's relay logs into its game's log), the session stand-in's and the local lobby's; each scrubbed (scrub)."""
    files = sorted(ctx.out.glob("*-*/latest.log")) + sorted(ctx.out.glob("*-*/stdout.log")) \
        + [ctx.out / "standin.log", ctx.out / "lobby.log"]
    out = []
    for f in files:
        t = read(f)
        if t:
            lines = [x[:400] for x in t.splitlines()[-n:]]
            out.append((f.relative_to(ctx.out).as_posix(), scrub("\n".join(lines), getattr(ctx, "secrets", ()))))
    return out


def print_log_tails(ctx):
    """A red run's log tails between BEGIN/END markers, on stdout (the CI log) and in $GITHUB_STEP_SUMMARY, so the run
    can be read without its artifact."""
    tails = log_tails(ctx)
    for label, text in tails:
        print(f"===== BEGIN {label} (last {TAIL_LINES} lines) =====\n{text}\n===== END {label} =====", flush=True)
    summ = os.environ.get("GITHUB_STEP_SUMMARY")
    if summ and tails:
        with open(summ, "a", encoding="utf-8") as fh:
            for label, text in tails:
                fh.write(f"\n<details><summary>{label} (last {TAIL_LINES} lines)</summary>\n\n````\n{text}\n````\n"
                         "</details>\n")


def finish(ctx, result):
    result["checks"] = ctx.checks.rows
    result["autoModpack_screens"] = ctx.amp_screens
    result["seconds"] = round(time.time() - ctx.t0)
    failed = ctx.checks.failed()
    result["verdict"] = "FAIL" if failed or not ctx.checks.rows else "PASS"
    (ctx.out / "result.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    md = [f"## Friends end-to-end, Minecraft {result['mc']}: **{result['verdict']}**", "",
          f"session `{result['session']}`, lobby `{result['lobby']}`, path `{result['path']}`"
          + (f", **negative control: {result['control']}**" if result.get("control") else "")
          + f", {result['seconds']} s", "", "| check | verdict | detail |", "|---|---|---|"]
    for r in ctx.checks.rows:
        md.append(f"| {r['title']} (`{r['id']}`) | {r['verdict']} | {str(r['detail']).replace('|', '/')[:200]} |")
    (ctx.out / "summary.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n".join(md), flush=True)
    if result["verdict"] != "PASS":
        print_log_tails(ctx)
    return 0 if result["verdict"] == "PASS" else 1


def make_parser():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--mc", default="1.21.8")
    ap.add_argument("--session", choices=("stub", "real"), default="stub")
    ap.add_argument("--lobby", choices=("local", "prod"), default="local")
    ap.add_argument("--credentials", help="--session real: the folder of mode-600 account files (credentials.py)")
    ap.add_argument("--path", choices=("relay", "lan"), default="relay")
    ap.add_argument("--moddyfriends", help="a Moddy Friends jar under test, replacing the installed one (default: the "
                    "jar the installer installs from the bundle's pin)")
    ap.add_argument("--bundle", help="the bundle id to install (default: the newest in bundles/ that lists --mc)")
    ap.add_argument("--mod-src", help="the mod/ folder --break builds from (default: this checkout's mod/)")
    ap.add_argument("--smoke", action="store_true", help="tier 2's short pass: only the checks that need a real "
                    "signed-in account (verdict.SMOKE_CHECKS); no voice, made-up account or next session")
    ap.add_argument("--host-mod", action="append", metavar="JAR", help="on demand: the host-only mod run (a jar put "
                    "in the host's mods/, synced to the friend, then deleted); repeatable")
    ap.add_argument("--with-moddy", action="store_true", help="install Moddy and the bundle's released Moddy Worlds "
                    "on both sides (default: --no-moddy)")
    ap.add_argument("--friend-bundle", metavar="ID", help="on demand: the friend installed earlier from bundle ID; it "
                    "joins the host (on --bundle) through AutoModpack's sync, then plays alone")
    ap.add_argument("--break", dest="break_", choices=("join-rule",), help="the negative control")
    ap.add_argument("--work", default=str(ROOT / "tests/e2e/friends/out/work"))
    ap.add_argument("--out", default=str(ROOT / "tests/e2e/friends/out/run"))
    ap.add_argument("--voice", action=argparse.BooleanOptionalAction, default=True,
                    help="measure Simple Voice Chat both ways (needs pulseaudio, ffmpeg and numpy)")
    ap.add_argument("--installer-jar", help="the installer jar (default: java/build/moddy-friends.jar, built if missing)")
    ap.add_argument("--seed-minecraft", help="a folder with Minecraft's files already (local runs: no second download)")
    return ap


def check_args(a):
    """-> an error message, or None."""
    if a.session == "real" and not a.credentials:
        return "--session real needs --credentials DIR"
    if a.session == "stub" and a.credentials:
        return "--credentials is for --session real"
    if a.session == "real" and a.lobby == "local":
        return "--session real signs in to Mojang, and the local lobby asks the stand-in: use --lobby prod"
    if a.session == "stub" and a.lobby == "prod":
        return "the production lobby asks Mojang, which knows no stand-in account: use --lobby local"
    if a.smoke and a.break_:
        return "--smoke is not a control run: drop --break"
    if a.smoke and a.path != "relay":
        return "--smoke checks the lobby and the relay: use --path relay"
    if a.host_mod and (a.smoke or a.break_):
        return "--host-mod is a run of its own: drop --smoke and --break"
    if a.friend_bundle and (a.smoke or a.break_ or a.host_mod):
        return "--friend-bundle is a run of its own: drop --smoke, --break and --host-mod"
    if a.friend_bundle and a.path != "relay":
        return "--friend-bundle joins through the relay: use --path relay"
    for j in a.host_mod or ():
        if not pathlib.Path(j).is_file():
            return f"--host-mod {j}: no such file"
    return None


def main(argv=None):
    a = make_parser().parse_args(argv)
    err = check_args(a)
    if err:
        print(f"harness: {err}", file=sys.stderr)
        return 2
    if a.smoke or a.host_mod or a.friend_bundle:
        a.voice = False
    return run(a)


if __name__ == "__main__":
    sys.exit(main())
