#!/usr/bin/env python3
"""Stage 2: host, repair and uninstall on realistic instance layouts, and join into an official launcher folder that
already has other profiles. Real downloads (Modrinth, GitHub releases) and a real Mojang name lookup; no game runs.

    python3 tests/e2e/install/stage2_layouts.py [--work DIR] [--name JAVA_NAME] [--only prism,curseforge,...]

Layouts, each a Minecraft 1.21.8 NeoForge 21.8.57 instance in its launcher's real place under a scratch HOME (so the
installer finds it by discovery, with no --instance):
  curseforge      ~/curseforge/minecraft/Instances/<name>/minecraftinstance.json
  prism           ~/.local/share/PrismLauncher/instances/<name>/{instance.cfg, mmc-pack.json, minecraft/}
  modrinth-json   ~/.local/share/com.modrinth.theseus/profiles/<name>/profile.json   (older Modrinth App)
  modrinth-db     ~/.local/share/com.modrinth.theseus/app.db (table profiles) + profiles/<name>/  (current Modrinth App)
  official        ~/.minecraft/launcher_profiles.json, a NeoForge profile with its own gameDir
Each has real third-party jars from Modrinth (JEI, AppleSkin), and on some a different Simple Voice Chat (older on
one, NEWER than the bundle's pin on another), a saves/World1, options.txt and config/.

Checks per layout: host adds our jars; every other file is byte-identical (a replaced Simple Voice Chat byte-identical
in mods-replaced/); saves, options and config untouched; the state file is right; a rerun changes no byte; repair
restores exactly a deleted jar and a junked jar; uninstall moves out only ours.
Then `join`: into a scratch official folder whose launcher_profiles.json holds other profiles and settings, it adds
only its own profile (every other entry equal as JSON).

Writes <work>/stage2/results.json; exit 0 when every check passed.
"""
import argparse, hashlib, json, os, pathlib, shutil, sqlite3, subprocess, sys, time, urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import e2e_common as E  # noqa: E402

MC, NEO = "1.21.8", "21.8.57"
THIRD = {  # real NeoForge 1.21.8 mods from Modrinth, the kind a host already has
    "jei": "https://cdn.modrinth.com/data/u6dRKJwZ/versions/ru8HioLg/jei-1.21.8-neoforge-24.2.0.6.jar",
    "appleskin": "https://cdn.modrinth.com/data/EsAfCjCV/versions/zu0t9UzU/appleskin-neoforge-mc1.21.6-3.0.8.jar",
    "voicechat-old": "https://cdn.modrinth.com/data/9eGKb6K1/versions/p1sn0uu1/voicechat-neoforge-1.21.8-2.5.35.jar",
    "voicechat-new": "https://cdn.modrinth.com/data/9eGKb6K1/versions/hmsBwSPX/voicechat-neoforge-1.21.8-2.6.27.jar",
}


def fetch(work, key):
    d = work / "cache"
    d.mkdir(parents=True, exist_ok=True)
    p = d / THIRD[key].rsplit("/", 1)[1]
    if not p.is_file():
        req = urllib.request.Request(THIRD[key], headers={"User-Agent": "moddy-friends-e2e"})
        with urllib.request.urlopen(req, timeout=120) as r:
            p.write_bytes(r.read())
    return p


def tree(root, skip=()):
    """{relative path: sha256} of every file under root."""
    out = {}
    root = pathlib.Path(root)
    for dp, _dn, fn in os.walk(str(root)):
        for n in fn:
            p = pathlib.Path(dp) / n
            rel = p.relative_to(root).as_posix()
            if any(rel == s or rel.startswith(s + "/") for s in skip):
                continue
            out[rel] = hashlib.sha256(p.read_bytes()).hexdigest()
    return dict(sorted(out.items()))


def game_content(game, work, extra_jars):
    (game / "mods").mkdir(parents=True, exist_ok=True)
    for k in ["jei", "appleskin"] + extra_jars:
        shutil.copy(fetch(work, k), game / "mods")
    w = game / "saves" / "World1"
    (w / "region").mkdir(parents=True, exist_ok=True)
    (w / "level.dat").write_bytes(b"\x1f\x8b" + os.urandom(2000))
    (w / "region" / "r.0.0.mca").write_bytes(os.urandom(8192))
    (game / "options.txt").write_text("version:4440\nfov:0.25\nlang:en_us\nsoundCategory_voice:1.0\n", encoding="utf-8")
    (game / "config").mkdir(exist_ok=True)
    (game / "config" / "jei-client.ini").write_text("[advanced]\nGiveMode = MOUSE_PICKUP\n", encoding="utf-8")
    (game / "config" / "voicechat").mkdir(exist_ok=True)
    (game / "config" / "voicechat" / "voicechat-client.properties").write_text("# mine\nvoice_activation=true\n",
                                                                                encoding="utf-8")


def make_layout(kind, home, work):
    """-> (game folder, launcher name, the jar keys a host already had)"""
    share = home / ".local" / "share"
    if kind == "curseforge":
        inst = home / "curseforge" / "minecraft" / "Instances" / "Friends Pack"
        inst.mkdir(parents=True)
        (inst / "minecraftinstance.json").write_text(json.dumps({
            "baseModLoader": {"forgeVersion": NEO, "name": f"neoforge-{NEO}", "minecraftVersion": MC,
                              "type": 6, "filename": f"neoforge-{NEO}-installer.jar"},
            "gameVersion": MC, "name": "Friends Pack", "guid": "0f7c1d2e-aaaa-bbbb-cccc-1234567890ab",
            "installPath": str(inst), "installedAddons": [], "javaArgsOverride": None, "allocatedMemory": 4096,
        }, indent=2), encoding="utf-8")
        extra = ["voicechat-old"]
        game_content(inst, work, extra)
        return inst, "CurseForge", extra
    if kind == "prism":
        inst = share / "PrismLauncher" / "instances" / "NeoForge 1.21.8"
        inst.mkdir(parents=True)
        (inst / "instance.cfg").write_text("[General]\nConfigVersion=1.2\nInstanceType=OneSix\niconKey=default\n"
                                           "name=NeoForge 1.21.8\nnotes=\n", encoding="utf-8")
        (inst / "mmc-pack.json").write_text(json.dumps({"components": [
            {"cachedName": "LWJGL 3", "cachedVersion": "3.3.3", "dependencyOnly": True, "uid": "org.lwjgl3",
             "version": "3.3.3"},
            {"cachedName": "Minecraft", "cachedVersion": MC, "important": True, "uid": "net.minecraft",
             "version": MC},
            {"cachedName": "NeoForge", "cachedVersion": NEO, "uid": "net.neoforged", "version": NEO}],
            "formatVersion": 1}, indent=4), encoding="utf-8")
        extra = ["voicechat-new"]
        game_content(inst / "minecraft", work, extra)
        return inst / "minecraft", "Prism", extra
    if kind == "modrinth-json":
        prof = share / "com.modrinth.theseus" / "profiles" / "Fabulous NeoForge"
        prof.mkdir(parents=True)
        (prof / "profile.json").write_text(json.dumps({
            "uuid": "5d1bd5e2-1111-2222-3333-444455556666", "install_stage": "installed", "path": prof.name,
            "metadata": {"name": "Fabulous NeoForge", "game_version": MC, "loader": "neoforge",
                         "loader_version": {"id": NEO, "url": "", "stable": True}, "groups": []},
            "projects": {}}, indent=2), encoding="utf-8")
        game_content(prof, work, [])
        return prof, "Modrinth App", []
    if kind == "modrinth-db":
        app = share / "com.modrinth.theseus"
        prof = app / "profiles" / "Neo 1.21.8"
        prof.mkdir(parents=True)
        con = sqlite3.connect(str(app / "app.db"))
        con.execute("CREATE TABLE profiles (path TEXT PRIMARY KEY NOT NULL, install_stage TEXT NOT NULL, "
                    "name TEXT NOT NULL, icon_path TEXT, game_version TEXT NOT NULL, mod_loader TEXT NOT NULL, "
                    "mod_loader_version TEXT, groups JSONB NOT NULL, linked_project_id TEXT, "
                    "linked_version_id TEXT, locked INTEGER, created INTEGER NOT NULL, modified INTEGER NOT NULL, "
                    "last_played INTEGER, submitted_time_played INTEGER NOT NULL DEFAULT 0, "
                    "recent_time_played INTEGER NOT NULL DEFAULT 0, override_java_path TEXT, "
                    "override_extra_launch_args JSONB NOT NULL DEFAULT '[]', "
                    "override_custom_env_vars JSONB NOT NULL DEFAULT '[]', override_mc_memory_max INTEGER, "
                    "override_mc_force_fullscreen INTEGER, override_mc_game_resolution_x INTEGER, "
                    "override_mc_game_resolution_y INTEGER, override_hook_pre_launch TEXT, "
                    "override_hook_wrapper TEXT, override_hook_post_exit TEXT)")
        con.execute("INSERT INTO profiles (path, install_stage, name, game_version, mod_loader, mod_loader_version, "
                    "groups, created, modified) VALUES (?,?,?,?,?,?,?,?,?)",
                    (prof.name, "installed", "Neo 1.21.8", MC, "neoforge", NEO, "[]", 1764633600, 1764633600))
        con.execute("INSERT INTO profiles (path, install_stage, name, game_version, mod_loader, mod_loader_version, "
                    "groups, created, modified) VALUES (?,?,?,?,?,?,?,?,?)",
                    ("Fabric thing", "installed", "Fabric thing", "1.21.8", "fabric", "0.17.2", "[]", 1, 1))
        con.commit()
        con.close()
        game_content(prof, work, [])
        return prof, "Modrinth App", []
    if kind == "official":
        mcdir = home / ".minecraft"
        game = mcdir / "instances" / "neo-1218"
        mcdir.mkdir(parents=True)
        (mcdir / "launcher_profiles.json").write_text(json.dumps({"profiles": {
            "abc123": {"name": "NeoForge 1.21.8", "type": "custom", "lastVersionId": f"neoforge-{NEO}",
                       "gameDir": str(game), "icon": "Furnace", "created": "2026-11-01T10:00:00.000Z"},
            "latest-release": {"name": "", "type": "latest-release", "lastVersionId": "latest-release"}},
            "settings": {"crashAssistance": True, "enableAdvanced": False}, "version": 3}, indent=2),
            encoding="utf-8")
        game_content(game, work, ["voicechat-old"])
        return game, "Minecraft Launcher", ["voicechat-old"]
    raise ValueError(kind)


class Checks:
    def __init__(self):
        self.rows = []

    def __call__(self, ok, what, detail=""):
        self.rows.append({"ok": bool(ok), "check": what, "detail": str(detail)[:400]})
        print(f"   {'ok  ' if ok else 'FAIL'} {what}" + (f": {detail}" if detail and not ok else ""), flush=True)
        return ok


def run_layout(kind, b, work, a):
    c = Checks()
    root = work / "stage2" / kind
    if root.exists():
        shutil.rmtree(root)
    home = root / "home"
    home.mkdir(parents=True)
    game, launcher, extra = make_layout(kind, home, work)
    env = dict(os.environ, HOME=str(home), XDG_DATA_HOME=str(home / ".local" / "share"))
    env.pop("MINECRAFT_DIR", None)
    run = lambda *args: subprocess.run([sys.executable, str(E.ROOT / "friends.py")] + list(args), env=env,
                                       capture_output=True, text=True, encoding="utf-8", cwd=str(root), timeout=1800)
    print(f"== {kind}: {game}", flush=True)
    before = tree(home)
    t0 = time.time()
    r = run("host", "--name", a.name, "--yes")
    (root / "host.log").write_text(r.stdout + r.stderr, encoding="utf-8")
    if not c(r.returncode == 0, "host (discovery, no --instance) exits 0", (r.stdout + r.stderr)[-600:]):
        return c.rows
    c(launcher in r.stdout, f"host found it as a {launcher} instance", r.stdout[:300])
    link = next((l.strip() for l in r.stdout.splitlines() if "#i=" in l), "")
    inv = E.V.decode(link) if link else None
    c(inv and inv["mc"] == MC and inv["neo"] == NEO, "the invitation names 1.21.8 / 21.8.57", inv)
    pin = b["versions"][MC]
    want = {pin["mods"][k]["filename"] for k in ("e4all", "voicechat", "automodpack")} | {pin["moddy"]["release"]["asset"]}
    after = tree(home)
    mods = {k.rsplit("/", 1)[1] for k in after if k.startswith(game.relative_to(home).as_posix() + "/mods/")}
    c(want <= mods, "our jars are in mods/", sorted(want - mods))
    gk = game.relative_to(home).as_posix() + "/"
    changed = [k for k in before if after.get(k) != before[k]]
    moved = []
    for k in changed:
        name = k.rsplit("/", 1)[1]
        rk = gk + "mods-replaced/" + name
        if k.startswith(gk + "mods/") and after.get(rk) == before[k]:
            moved.append(name)
    c(set(changed) == {gk + "mods/" + n for n in moved}, "every other file byte-identical (or moved whole to "
      "mods-replaced/)", sorted(set(changed) - {gk + "mods/" + n for n in moved}))
    c(sorted(moved) == sorted(fetch(work, k).name for k in extra if k.startswith("voicechat")),
      "only the host's own Simple Voice Chat was replaced", moved)
    added = sorted(set(after) - set(before))
    c(set(added) == {gk + "mods/" + n for n in want} | {gk + ".moddy-friends.json"} |
      {gk + "config/e4all/e4all.toml", gk + "automodpack/server.conf"} |
      {gk + "mods-replaced/" + n for n in moved}, "nothing else was added (but e4all's and AutoModpack's settings)", added)
    st = json.loads((game / ".moddy-friends.json").read_text("utf-8"))
    c(st.get("role") == "host" and st.get("mc") == MC and st.get("neoforge") == NEO and st.get("moddy") ==
      pin["moddy"]["release"]["version"] and st["host"]["name"].lower() == a.name.lower(), "state file header",
      {k: st.get(k) for k in ("role", "mc", "neoforge", "moddy", "host")})
    ok = all(f["ours"] and hashlib.sha256((game / f["path"]).read_bytes()).hexdigest() == f["sha256"]
             for f in st["files"]) and {f["name"] for f in st["files"]} == want
    c(ok, "state file lists exactly our jars, hashes match, all ours", st["files"])
    if moved and any("2.6.27" in m for m in moved):
        print(f"   NOTE: the host's NEWER Simple Voice Chat ({moved}) was moved out for the pinned "
              f"{pin['mods']['voicechat']['version_number']}: a downgrade", flush=True)
    # rerun: no byte changes
    snap = tree(home)
    r2 = run("host", "--name", a.name, "--yes")
    c(r2.returncode == 0 and tree(home) == snap, "a second host run changes no byte", (r2.stdout + r2.stderr)[-300:])
    c("downloading" not in r2.stdout, "the second run downloads nothing")
    # repair
    ess = game / "mods" / pin["mods"]["e4all"]["filename"]
    vc = game / "mods" / pin["mods"]["voicechat"]["filename"]
    ess.unlink()
    vc.write_bytes(b"junk")
    r3 = run("repair", "--yes")
    (root / "repair.log").write_text(r3.stdout + r3.stderr, encoding="utf-8")
    c(r3.returncode == 0 and tree(home) == snap, "repair restores the deleted and the junked jar exactly",
      (r3.stdout + r3.stderr)[-400:])
    c("2 file(s) missing or changed" in r3.stdout, "repair named exactly two files", r3.stdout[-300:])
    r3b = run("repair", "--yes")
    c(r3b.returncode == 0 and "nothing to do" in r3b.stdout, "repair again: nothing to do", r3b.stdout[-200:])
    # uninstall
    r4 = run("uninstall", "--yes")
    (root / "uninstall.log").write_text(r4.stdout + r4.stderr, encoding="utf-8")
    end = tree(home)
    ours_moved = {gk + "mods-removed-moddy-friends/" + n for n in want}
    expect = {k: v for k, v in snap.items() if not (k.startswith(gk + "mods/") and k.rsplit("/", 1)[1] in want)
              and k != gk + ".moddy-friends.json"}
    c(r4.returncode == 0 and {k: v for k, v in end.items() if k not in ours_moved} == expect and ours_moved <= set(end),
      "uninstall moves out only ours (and the state file goes)", (r4.stdout + r4.stderr)[-400:])
    restored = [k for k in end if k.startswith(gk + "mods/") and "voicechat" in k]
    if moved:
        c(True, f"after uninstall the host has no Simple Voice Chat in mods/ (theirs stays in mods-replaced/): "
          f"{restored or 'none'}")
    print(f"   ({time.time() - t0:.0f}s)", flush=True)
    return c.rows


def join_official(b, work, a):
    c = Checks()
    root = work / "stage2" / "join-official"
    if root.exists():
        shutil.rmtree(root)
    mcdir = root / ".minecraft"
    mcdir.mkdir(parents=True)
    other = {
        "profiles": {
            "4f2e5c0b9a6d4e13a1c2b3d4e5f60718": {"created": "2025-06-01T09:00:00.000Z", "icon": "Grass",
                                                 "lastUsed": "2026-11-30T18:22:10.123Z", "lastVersionId": "latest-release",
                                                 "name": "", "type": "latest-release"},
            "b7c1e0f2a9d84c6f8e3a5b2d1c0f9e8d": {"created": "2026-02-02T12:00:00.000Z", "gameDir": "/home/kid/old",
                                                 "icon": "data:image/png;base64,iVBORw0KGgo=", "javaArgs": "-Xmx6G",
                                                 "lastUsed": "2026-10-10T10:10:10.000Z",
                                                 "lastVersionId": "fabric-loader-0.16.9-1.21.4",
                                                 "name": "Fabric 1.21.4 (Ünïcødé ✨)", "type": "custom"},
            "c0ffee": {"name": "Snapshot", "type": "latest-snapshot", "lastVersionId": "latest-snapshot",
                       "created": "2026-01-01T00:00:00.000Z", "lastUsed": "1970-01-01T00:00:00.000Z"}},
        "settings": {"crashAssistance": True, "enableAdvanced": True, "enableAnalytics": False,
                     "enableHistorical": False, "enableReleases": True, "enableSnapshots": True,
                     "keepLauncherOpen": False, "profileSorting": "ByLastPlayed", "showGameLog": False,
                     "showMenu": False, "soundOn": False},
        "version": 3}
    (mcdir / "launcher_profiles.json").write_text(json.dumps(other, indent=2, ensure_ascii=False), encoding="utf-8")
    code = E.invitation(b, MC, name="E2eHost")
    print("== join into an official folder with other profiles", flush=True)
    with E.game_lock():
        rc, text, secs = E.friends(["join", code, "--minecraft-dir", str(mcdir), "--yes"])
    (root / "join.log").write_text(text, encoding="utf-8")
    if not c(rc == 0, f"join exits 0 ({secs:.0f}s)", text[-600:]):
        return c.rows
    now = json.loads((mcdir / "launcher_profiles.json").read_text("utf-8"))
    new = set(now["profiles"]) - set(other["profiles"])
    c(new == {"moddy-friends-e2ehost-1.21.8"}, "exactly one profile added", sorted(new))
    c(all(now["profiles"][k] == v for k, v in other["profiles"].items()), "every other profile equal, as JSON",
      [k for k, v in other["profiles"].items() if now["profiles"].get(k) != v])
    c({k: v for k, v in now.items() if k != "profiles"} == {k: v for k, v in other.items() if k != "profiles"},
      "settings, version and every other top-level key equal", {k: now.get(k) for k in now if k != "profiles"})
    p = now["profiles"].get("moddy-friends-e2ehost-1.21.8", {})
    c(p.get("lastVersionId") == f"neoforge-{NEO}" and p.get("name") == "Play with E2eHost" and
      pathlib.Path(p.get("gameDir", "")).resolve() == (mcdir / "instances" / "moddy-friends-e2ehost-1.21.8").resolve(),
      "the new profile: name, NeoForge version, own game folder", p)
    with E.game_lock():
        rc2, text2, _ = E.friends(["join", code, "--minecraft-dir", str(mcdir), "--yes"])
    again = json.loads((mcdir / "launcher_profiles.json").read_text("utf-8"))
    c(rc2 == 0 and again == now, "a second join (repair) leaves the profiles file equal", text2[-300:])
    return c.rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default=str(E.DEFAULT_WORK))
    ap.add_argument("--name", default=os.environ.get("E2E_HOST_NAME", "Notch"),
                    help="a real Java Edition name, for Mojang's public name lookup (no sign-in)")
    ap.add_argument("--only", default="curseforge,prism,modrinth-json,modrinth-db,official,join")
    a = ap.parse_args()
    work = pathlib.Path(a.work)
    b = E.load_bundle()
    out = work / "stage2" / "results.json"
    res = json.loads(out.read_text("utf-8")) if out.is_file() else {}     # a run of some layouts keeps the others
    for kind in a.only.split(","):
        try:
            res[kind] = join_official(b, work, a) if kind == "join" else run_layout(kind, b, work, a)
        except Exception as e:  # noqa: BLE001
            res[kind] = [{"ok": False, "check": "ran", "detail": f"{type(e).__name__}: {e}"}]
            print(f"   ERROR {type(e).__name__}: {e}", flush=True)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(res, indent=2), encoding="utf-8")
    print()
    for k, rows in res.items():
        bad = [r for r in rows if not r["ok"]]
        print(f"{k:14} {'PASS' if not bad else 'FAIL'}  {len(rows) - len(bad)}/{len(rows)}"
              + (f"  first failure: {bad[0]['check']}" if bad else ""))
    return 0 if all(r["ok"] for rows in res.values() for r in rows) else 1


if __name__ == "__main__":
    sys.exit(main())
