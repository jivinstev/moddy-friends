"""host, join, repair and uninstall.

Writes only: jars named by the bundle into an instance's mods/ (a jar of the same mod id moved to mods-replaced/, as
the vendored player-install does), the state file next to mods/, for a host two settings files (configs.py: e4all's
Online Mode, AutoModpack's pack), and -- for a guest -- NeoForge, Minecraft's own files, the Launcher's Java and one new
launcher profile with its own game folder (all through the vendored player-install). The host's other mods and settings
reach a friend through AutoModpack when they join (F17), not through this installer. Never launches the game, never
handles an account token, never touches a launcher's database.
"""
import hashlib, os, pathlib, re

from . import bundle as B, configs as C, friendlist as FL, instances as I, invite as V, state as S
from .mmvu import FM, IP, PI, RI

Refuse = PI.Refuse
MODDY_JAR = re.compile(r"moddingfromamod-([0-9]+\.[0-9]+\.[0-9]+)\+mc([0-9.]+)\.jar")
REMOVED = "mods-removed-moddy-friends"
REPLACED = "mods-replaced"         # where the vendored place() moves a jar of the same mod id (install-port's name)
AUTOMODPACK_LINE = ("{host}'s other mods and settings come from {host}'s game when you first join (AutoModpack); they stay "
                    "in this profile, never in your own games.")
FAMILY = ("On a player's Microsoft account in a family group, a guardian must allow multiplayer once, in Microsoft "
          "Family Safety (family.microsoft.com: the player's Xbox settings, \"You can join multiplayer games\").")


def interim_lines(b, mc):
    """One line per mod the bundle pins as a pre-release for `mc`: only an interim bundle may (F21), and the player is
    told so."""
    vm = b["versions"][mc]["mods"]
    return [f"NOTE: {b['mods'][k]['name']} {vm[k]['version_number']} is a pre-release: bundle {b['id']} is an interim "
            f"one ({b['interim']})." for k in B.enabled_mods(b) if vm[k].get("prerelease") is True]


def no_moddy_line(mc):
    return (f"Moddy is not available for Minecraft {mc} yet (no release for that version): friend play works "
            "without it, everyone just plays without the wish watch.")


# ── the files of a set ─────────────────────────────────────────────────────────────────────────────────────────────
def file_specs(b, mc, moddy, worlds):
    """[{key, name, url, size, algo, hash}] for Minecraft `mc`: the bundle's mods, then Moddy `moddy` and the worlds."""
    v = b["versions"][mc]
    out = []
    for k in B.enabled_mods(b):
        p = v["mods"][k]
        out.append({"key": k, "name": p["filename"], "url": p["url"], "size": p["size"], "algo": "sha512",
                    "hash": p["sha512"]})
    if moddy:
        p = V.moddy_release(b, mc, moddy)
        out.append({"key": "moddy", "name": p["asset"], "url": p["url"], "size": p["size"], "algo": "sha256",
                    "hash": p["sha256"]})
        for w in worlds:
            p = V.world_release(b, mc, w)
            out.append({"key": f"worlds-{w}", "name": p["asset"], "url": p["url"], "size": p["size"], "algo": "sha256",
                        "hash": p["sha256"]})
    return out


def specs_from_state(st):
    out = []
    for f in st["files"]:
        algo = "sha512" if f.get("sha512") else "sha256"
        out.append({"key": f.get("key"), "name": f["name"], "url": f["url"], "size": f.get("size"), "algo": algo,
                    "hash": f[algo], "ours": f.get("ours", True)})
    return out


def fetch_checked(net, spec):
    data = net.get(spec["url"])
    got = hashlib.new(spec["algo"], data).hexdigest()
    if got != spec["hash"]:
        raise Refuse(f"{spec['name']}: its {spec['algo']} does not match the bundle's pin -- nothing was written")
    return data


def install_files(game_dir, specs, net, log=print, prev=None):
    """Every jar of `specs` into <game_dir>/mods: all downloaded and checked first, then placed by the vendored
    player-install `place` (a jar already there byte for byte is left alone; a jar with one of the same mod ids is
    moved to mods-replaced/). -> (the state file's `files`, the jars moved to mods-replaced/: `replaced`)."""
    mods = pathlib.Path(game_dir) / "mods"
    was_ours = {f["name"] for f in (prev or {}).get("files", []) if f.get("ours", True)}
    data, jars, files = {}, [], []
    for s in specs:
        dest = mods / s["name"]
        present = dest.is_file() and RI.sha_file(dest, s["algo"]) == s["hash"]
        if present:
            blob = dest.read_bytes()
        else:
            log(f"  downloading {s['name']}")
            blob = fetch_checked(net, s)
        sha256 = hashlib.sha256(blob).hexdigest()
        try:
            modids = sorted(IP.jar_modids(blob))
        except Exception:
            raise Refuse(f"{s['name']}: not a readable mod jar -- nothing was written")
        data[s["name"]] = blob
        jars.append({"name": s["name"], "sha256": sha256, "modids": modids})
        ours = s.get("ours", (not present) or s["name"] in was_ours)
        e = {"key": s["key"], "name": s["name"], "path": "mods/" + s["name"], "url": s["url"], "size": len(blob),
             "sha256": sha256, "ours": bool(ours)}
        if s["algo"] == "sha512":
            e["sha512"] = s["hash"]
        files.append(e)
    replaced = [r for r in replaced_by(mods, jars) if r["name"] not in was_ours]   # our own older jar is not theirs
    PI.place(mods, jars, data, log)
    return files, replaced


def replaced_by(mods_dir, jars):
    """The jars in `mods_dir` that the vendored place() will move to mods-replaced/ for `jars` (its rule, read before
    anything moves: another jar with one of the same mod ids), as state entries {"name", "sha256", "modids"}."""
    mods_dir = pathlib.Path(mods_dir)
    want = {m for j in jars for m in j["modids"]}
    names = {j["name"] for j in jars}
    out = []
    for p in sorted(mods_dir.glob("*.jar")) if mods_dir.is_dir() else []:
        if p.name in names:
            continue
        try:
            ids = sorted(IP.jar_modids(p.read_bytes()))
        except Exception:
            continue
        if set(ids) & want:
            out.append({"name": p.name, "sha256": RI.sha_file(p, "sha256"), "modids": ids})
    return out


def merge_replaced(prev, new):
    """Every jar this installer has moved aside in this instance, across runs (the newest record of a name wins)."""
    by = {r["name"]: r for r in ((prev or {}).get("replaced") or [])}
    by.update({r["name"]: r for r in new})
    return [by[k] for k in sorted(by)]


# ── host ───────────────────────────────────────────────────────────────────────────────────────────────────────────
def load_bundle(net, bid=None, folder=None):
    try:
        return B.fetch(bid, net, folder) if bid else B.newest_local(folder)
    except B.BadBundle as e:
        raise Refuse(str(e))


def supported_line(b):
    return ", ".join(V.sorted_mc(b["versions"]))


def unsupported_refusal(b, name, mc):
    return Refuse(f"{name} is Minecraft {mc}, which is not supported: {V.why_unsupported(b, mc)}. This installer "
                  f"supports {supported_line(b)} (bundle {b['id']}). Make a NeoForge instance of one of those.")


def describe(b, i):
    """An instance as the picker shows it; an unsupported one says why it is not offered."""
    d = I.describe(i)
    return d if i["mc"] in b["versions"] else f"{d} -- not supported: {V.why_unsupported(b, i['mc'])}"


def pick_instance(a, ask, log, roots=None, b=None):
    """The instance to host from. Only instances of a Minecraft version the bundle supports can be chosen; the others
    are listed with the reason, and the default is the first supported one."""
    if a.instance:
        i = I.identify(a.instance, a.minecraft_dir, roots)
        if not i:
            raise Refuse(f"--instance {a.instance}: not a NeoForge instance this installer can read (it reads the "
                         "official launcher's profiles, Prism/MultiMC, the Modrinth App and CurseForge)")
        if b is not None and i["mc"] not in b["versions"]:
            raise unsupported_refusal(b, i["name"], i["mc"])
        return i
    found = I.discover(a.minecraft_dir, roots)
    if not found:
        raise Refuse("no NeoForge instance found: make one in your launcher (a NeoForge profile or instance), "
                     "or name its folder with --instance")
    ok = [i for i in found if b is None or i["mc"] in b["versions"]]
    if not ok:
        raise Refuse(f"no NeoForge instance of a supported Minecraft version (this installer supports "
                     f"{supported_line(b)}, bundle {b['id']}):\n  " + "\n  ".join(describe(b, i) for i in found)
                     + "\nMake a NeoForge instance of one of those versions in your launcher.")
    if len(ok) > 1 and ask.yes:
        raise Refuse("several NeoForge instances found; name one with --instance:\n  " +
                     "\n  ".join(describe(b, i) if b else I.describe(i) for i in found))
    skipped = [i for i in found if i not in ok]
    if skipped:
        log("Not offered (its Minecraft version is not supported):")
        for i in skipped:
            log(f"  - {describe(b, i)}")
    if len(ok) == 1:
        log(f"Using {I.describe(ok[0])}")
    return ask.choose("Which instance do you play in?", [(i, I.describe(i)) for i in ok], 0)


def host_moddy(b, mc, mods_dir, want, log):
    """-> the Moddy version for the invitation, or None. An installed Moddy jar whose version and bytes are a release
    the bundle pins is kept; otherwise the bundle's newest full release."""
    if not want:
        return None
    m = b["versions"][mc].get("moddy")
    if not m or not any(m.get(k) for k in B.SLOTS):
        log("NOTE: " + no_moddy_line(mc))
        return None
    for p in sorted(pathlib.Path(mods_dir).glob("moddingfromamod-*.jar")) if pathlib.Path(mods_dir).is_dir() else []:
        hit = MODDY_JAR.fullmatch(p.name)
        r = V.moddy_release(b, mc, hit.group(1)) if hit and hit.group(2) == mc else None
        if r and r["asset"] == p.name and RI.sha_file(p, "sha256") == r["sha256"]:
            return r["version"]
    if not m.get("release"):
        other = m.get("unknown") or m.get("prerelease")
        why = ("whether it is a full release could not be checked when the bundle was pinned" if m.get("unknown")
               else "it is a pre-release")
        log(f"NOTE: the bundle's Moddy for Minecraft {mc} is {other['version']}, and {why}; this installer installs "
            "full releases: no Moddy this time.")
        return None
    return m["release"]["version"]


def host_name(net, name, ask):
    if not name:
        if ask.yes:
            raise Refuse("--yes needs --name: your Minecraft Java Edition name")
        name = ask._read("Your Minecraft Java Edition name: ").strip()
    return java_account(net, name, "your")


def java_account(net, name, whose):
    """{"name" (as Mojang spells it), "uuid"} of the Java account `name`, checked with Mojang; `whose` ("your",
    "their") is whose in-game name the refusal says it is."""
    if not V.NAME_RE.fullmatch(name or ""):
        raise Refuse(f"{name!r} is not a Java Edition name (3-16 letters, digits or _)")
    try:
        prof = net.mojang_profile(name)
    except (OSError, ValueError) as e:
        raise Refuse(f"Mojang's name lookup could not be reached ({e}); check your connection and run this again")
    if prof is None:
        raise Refuse(f"there is no Java Edition account named {name!r}: check the spelling (it is {whose} in-game name)")
    uid, canon = str(prof.get("id", "")).lower().replace("-", ""), prof.get("name")
    if not (V.UUID_RE.fullmatch(uid) and V.NAME_RE.fullmatch(canon or "")):
        raise Refuse("Mojang's answer for that name was not a Java account")
    return {"name": canon, "uuid": uid}


def host(a, net, ask, log=print, roots=None, bundle_dir=None):
    b = load_bundle(net, a.bundle, bundle_dir)
    inst = pick_instance(a, ask, log, roots, b)
    mc = inst["mc"]
    if mc not in b["versions"]:
        raise unsupported_refusal(b, inst["name"], mc)
    v = b["versions"][mc]
    game = inst["game_dir"]
    prev = S.read(game)
    worlds = [w for w in (a.worlds or "").split(",") if w]
    bad = [w for w in worlds if w not in V.WORLDS]
    if bad:
        raise Refuse(f"--worlds: unknown {', '.join(bad)} (there are: {', '.join(V.WORLDS)})")
    worlds = [w for w in V.WORLDS if w in worlds]
    moddy = host_moddy(b, mc, game / "mods", not a.no_moddy, log)
    if worlds and not moddy:
        raise Refuse("Moddy Worlds need Moddy, and Moddy is not part of this install")
    for w in worlds:
        if V.world_release(b, mc, w) is None:
            raise Refuse(f"bundle {b['id']} pins no full release of Moddy Worlds {w} for Minecraft {mc}"
                         + (" (Moddy Worlds were not pinned in this bundle)" if v.get("worlds") is None else ""))
    for w in worlds:
        core_pin = V.world_release(b, mc, w).get("requires_core")
        if V.world_needs_newer(b, mc, w, moddy):
            raise Refuse(f"Moddy Worlds {w} {V.world_release(b, mc, w)['version']} needs Moddy {core_pin} or newer, and "
                         f"this install has Moddy {moddy} (bundle {b['id']}'s newest full release for Minecraft {mc}): "
                         "the game would refuse to start. Host without --worlds for now.")
        if core_pin and core_pin != moddy:
            log(f"NOTE: Moddy Worlds {w} {V.world_release(b, mc, w)['version']} was built against Moddy {core_pin}; "
                f"this install has Moddy {moddy}.")
        if V.world_release(b, mc, w) is not (b["versions"][mc]["worlds"][w] or {}).get("release"):
            log(f"NOTE: Moddy Worlds {w}: whether {V.world_release(b, mc, w)['version']} is a full release could not "
                "be checked when the bundle was pinned.")
    who = host_name(net, a.name, ask)
    specs = file_specs(b, mc, moddy, worlds)
    log("")
    log(f"Plan: {inst['name']} ({inst['launcher']}), Minecraft {mc}, bundle {b['id']}")
    for s in specs:
        log(f"  {s['name']}")
    log(f"  into {game / 'mods'} (other jars stay; an older copy of one of these is moved to mods-replaced/)")
    log(f"  and the settings {C.E4ALL} (Online Mode on), {C.AMP} (what AutoModpack sends your friends) and "
        f"{C.AMP_CLIENT} (AutoModpack keeps Moddy Friends)")
    if inst["neoforge"] != v["neoforge"]:
        log(f"  your instance runs NeoForge {inst['neoforge']}; your friends get {v['neoforge']} (the bundle's). If the "
            "game refuses to start, update NeoForge in your launcher to that version.")
    for line in interim_lines(b, mc):
        log(line)
    inv = {"host": who, "mc": mc, "neo": v["neoforge"], "bundle": b["id"], "moddy": moddy, "worlds": worlds}
    code = V.encode(inv)
    if a.dry_run:
        log("")
        log("Dry run: the invitation link this would produce (do not send it: nothing is installed yet):")
        log(f"  {V.link(code)}")
        log("--dry-run: nothing was written.")
        return 0
    if not ask.confirm("Install it?"):
        raise Refuse("stopped: nothing was written")
    files, replaced = install_files(game, specs, net, log, prev)
    stale = [f for f in (prev or {}).get("files", []) if f.get("ours", True) and f["name"] not in {x["name"] for x in files}]
    move_out(game, stale, log)
    config = C.apply_host(game, log, prev)
    S.write(game, {"role": "host", "bundle": b["id"], "mc": mc, "neoforge": v["neoforge"], "host": who,
                   "moddy": moddy, "worlds": worlds, "profile": inst.get("profile"), "files": files,
                   "replaced": merge_replaced(prev, replaced), "config": config})
    log("")
    log("Done. Your invitation link:")
    log(f"  {V.link(code)}")
    for line in host_next(inst["name"]):
        log(line)
    if not moddy and not a.no_moddy:
        log("  (Moddy is not in this invitation; see the note above.)")
    return 0


def host_next(name):
    """What the host does after `host`."""
    return ["Send it to your friends: the page tells them how to install. Next steps for you:",
            "  1. Add each friend to your friends list by their Java name: friends add NAME (or Friends in the window).",
            f"  2. Open your launcher, play \"{name}\", open a world and choose Open to LAN.",
            "  3. Send your friends the address e4all puts in the chat: they join with it (Multiplayer, Direct Connection).",
            "     When a friend first joins, AutoModpack gives them the rest of your mods and settings."]


def guest_next(profile, hn):
    """What a friend does after `join`."""
    return ["Done. Next:",
            f"  1. Open the Minecraft Launcher, pick the profile \"{profile}\" and press Play (sign in if asked).",
            f"  2. Ask {hn} to add your Java name to their friends list, and for the address of their game.",
            "  3. Choose Multiplayer, then Direct Connection, and paste the address. The first time, AutoModpack fetches",
            f"     {hn}'s other mods and settings and restarts the game once.",
            "  " + FAMILY]


# ── join ───────────────────────────────────────────────────────────────────────────────────────────────────────────
def guest_target(mcdir, inv):
    hn = inv["host"]["name"]
    pid = f"moddy-friends-{hn.lower()}-{inv['mc']}"
    return {"kind": "new", "profile": pid, "name": f"Play with {hn}", "dir": pathlib.Path(mcdir) / "instances" / pid}


def default_mcdir():
    return pathlib.Path(os.environ.get("MINECRAFT_DIR") or FM.official_default())


def join(a, net, ask, log=print, game=None, plat=None, bundle_dir=None):
    """`game(net, plat, mcdir, mc, neo, dry, log) -> version id` installs NeoForge (default: the vendored
    player-install's ensure_game); the tests put a fake in its place."""
    try:
        inv = V.decode(a.code)
        b = load_bundle(net, inv["bundle"], bundle_dir)
        V.check_against_bundle(inv, b)
    except V.BadInvite as e:
        raise Refuse(f"invitation refused: {e}")
    mcdir = pathlib.Path(a.minecraft_dir).expanduser() if a.minecraft_dir else default_mcdir()
    target = guest_target(mcdir, inv)
    d = target["dir"]
    prev = S.read(d)
    if prev is None and d.is_dir() and any(d.iterdir()):
        raise Refuse(f"{d} exists and was not made by this installer -- refusing to touch it")
    if prev and (prev.get("role") != "guest" or (prev.get("host") or {}).get("uuid") != inv["host"]["uuid"]):
        raise Refuse(f"{d} belongs to another invitation -- refusing to touch it")
    specs = file_specs(b, inv["mc"], inv["moddy"], inv["worlds"])
    hn = inv["host"]["name"]
    log("")
    log(f"Invitation from {hn}: Minecraft {inv['mc']}, NeoForge {inv['neo']}, bundle {b['id']}"
        + (" (already installed: this run repairs it)" if prev else ""))
    for s in specs:
        log(f"  {s['name']}")
    log(f"  into a new launcher profile \"{target['name']}\", game folder {d}")
    log(f"  {AUTOMODPACK_LINE.format(host=hn)}")
    for line in interim_lines(b, inv["mc"]):
        log(line)
    if inv["moddy"] is None:
        log("NOTE: " + no_moddy_line(inv["mc"]) if not (b["versions"][inv["mc"]].get("moddy") or {}).get("release")
            else f"NOTE: {hn} plays without Moddy, so this install has none.")
    game = game or (lambda n, p, m, mc, neo, dry, lg: PI.ensure_game(n, p, m, mc, neo, dry, lg)[0])
    plat = plat or RI.Plat.host()
    if a.dry_run:
        game(net, plat, mcdir, inv["mc"], inv["neo"], True, log)
        log("--dry-run: nothing was written.")
        return 0
    if not ask.confirm("Install it?"):
        raise Refuse("stopped: nothing was written")
    vid = game(net, plat, mcdir, inv["mc"], inv["neo"], False, log)
    files, replaced = install_files(d, specs, net, log, prev)
    stale = [f for f in (prev or {}).get("files", []) if f.get("ours", True) and f["name"] not in {x["name"] for x in files}]
    move_out(d, stale, log)
    PI.add_profile(mcdir, target, vid, inv["mc"], False, log)
    config = [C.apply_player(d, log, prev)]
    S.write(d, {"role": "guest", "bundle": b["id"], "mc": inv["mc"], "neoforge": inv["neo"], "host": inv["host"],
                "moddy": inv["moddy"], "worlds": inv["worlds"], "profile": target["profile"], "files": files,
                "replaced": merge_replaced(prev, replaced), "config": config})
    log("")
    for line in guest_next(target["name"], hn):
        log(line)
    return 0


# ── repair and uninstall ───────────────────────────────────────────────────────────────────────────────────────────
def find_state_dir(a, ask, roots=None):
    if a.instance:
        d = pathlib.Path(a.instance).expanduser()
        i = I.identify(d, a.minecraft_dir, roots)
        for cand in ([i["game_dir"]] if i else []) + [d]:
            if S.path(cand).is_file():
                return cand
        raise Refuse(f"{a.instance}: this installer has installed nothing there (no {S.NAME})")
    mcdir = pathlib.Path(a.minecraft_dir).expanduser() if a.minecraft_dir else default_mcdir()
    cands = [i["game_dir"] for i in I.discover(mcdir, roots)]
    cands += sorted(p for p in (mcdir / "instances").iterdir() if p.is_dir()) if (mcdir / "instances").is_dir() else []
    seen, found = set(), []
    for c in cands:
        k = os.path.normcase(os.path.realpath(str(c)))
        if k not in seen and S.path(c).is_file():
            seen.add(k)
            found.append(pathlib.Path(c))
    if not found:
        raise Refuse("nothing installed by this installer was found; name the folder with --instance")
    if len(found) > 1 and ask.yes:
        raise Refuse("several installs found; name one with --instance:\n  " + "\n  ".join(map(str, found)))
    return ask.choose("Which install?", [(f, str(f)) for f in found], 0)


def repair(a, net, ask, log=print, roots=None):
    d = find_state_dir(a, ask, roots)
    try:
        st = S.read(d)
    except S.BadState as e:
        raise Refuse(str(e))
    todo = [s for s in specs_from_state(st)
            if not ((d / "mods" / s["name"]).is_file() and RI.sha_file(d / "mods" / s["name"], s["algo"]) == s["hash"])]
    cfg = C.to_fix(d, st)
    if not todo and not cfg:
        log(f"{d}: every file is in place; nothing to do.")
        return 0
    log(f"{d}: {len(todo) + len(cfg)} file(s) missing or changed: {', '.join([s['name'] for s in todo] + cfg)}")
    if a.dry_run:
        log("--dry-run: nothing was written.")
        return 0
    if todo:
        _files, replaced = install_files(d, todo, net, log, st)
        if replaced:
            S.write(d, {**st, "replaced": merge_replaced(st, replaced)})
    C.repair(d, st, log)
    log("Repaired.")
    return 0


def move_out(game_dir, files, log=print):
    out = pathlib.Path(game_dir) / REMOVED
    for f in files:
        p = pathlib.Path(game_dir) / "mods" / f["name"]
        if not p.is_file():
            continue
        out.mkdir(exist_ok=True)
        dest, n = out / f["name"], 1
        while dest.exists():
            dest, n = out / f"{f['name']}.{n}", n + 1
        os.replace(p, dest)
        log(f"  moved {f['name']} to {REMOVED}/")


def restore_replaced(game_dir, rec, log=print):
    """Each jar the state file says this installer moved to mods-replaced/ goes back into mods/ -- only when it is
    still there byte for byte and nothing of that name is in mods/ (otherwise it stays, and the player is told)."""
    game_dir = pathlib.Path(game_dir)
    for r in rec:
        src, dest = game_dir / REPLACED / r["name"], game_dir / "mods" / r["name"]
        if not src.is_file():
            log(f"  {r['name']} is no longer in {REPLACED}/: not put back")
        elif RI.sha_file(src, "sha256") != r["sha256"]:
            log(f"  {REPLACED}/{r['name']} has changed since it was moved there: left where it is")
        elif dest.exists():
            log(f"  mods/{r['name']} already exists: {REPLACED}/{r['name']} left where it is")
        else:
            dest.parent.mkdir(parents=True, exist_ok=True)
            os.replace(src, dest)
            log(f"  put back {r['name']} (from {REPLACED}/)")


def uninstall(a, net, ask, log=print, roots=None):
    d = find_state_dir(a, ask, roots)
    try:
        st = S.read(d)
    except S.BadState as e:
        raise Refuse(str(e))
    ours = [f for f in st["files"] if f.get("ours", True)]
    log(f"{d}: moving {len(ours)} file(s) this installer put there to {REMOVED}/; nothing else is touched.")
    rec = st.get("replaced")
    if rec is None:
        log(f"This install's record holds no list of the jars it moved to {REPLACED}/ (an older installer wrote it), "
            f"so none is put back: if you want one back, move it from {d / REPLACED} into mods/ yourself.")
    elif rec:
        log(f"Then it puts back the {len(rec)} jar(s) it moved to {REPLACED}/: {', '.join(r['name'] for r in rec)}.")
    if a.dry_run:
        log("--dry-run: nothing was written.")
        return 0
    if not ask.confirm("Uninstall?"):
        raise Refuse("stopped: nothing was changed")
    move_out(d, ours, log)
    restore_replaced(d, rec or [], log)
    C.uninstall(d, st, log)
    S.path(d).unlink()
    if st.get("role") == "guest" and st.get("profile"):
        log(f"The launcher profile stays: delete \"Play with {(st.get('host') or {}).get('name')}\" in the Minecraft Launcher if you no longer want it "
            f"(its game folder, with any worlds, is {d}).")
    log("Uninstalled.")
    return 0


# ── the friends list ───────────────────────────────────────────────────────────────────────────────────────────────
def friends_cmd(a, net, log=print, friends_file=None):
    """friends list | add NAME | remove NAME-OR-UUID (friendlist.py). `friends_file`: the file (default: this computer
    user's, FL.default_path())."""
    path = pathlib.Path(friends_file) if friends_file else FL.default_path()
    try:
        if a.action == "list":
            if a.who is not None:
                raise Refuse(f"friends list takes no name (got {a.who!r})")
            for line in friends_lines(FL.read(path), path):
                log(line)
            return 0
        if a.who is None:
            raise Refuse(f"friends {a.action} needs a friend's Java name: friends {a.action} NAME")
        if a.action == "add":
            who = java_account(net, a.who.strip(), "their")
            got, old = FL.add(path, who["uuid"], who["name"])
            log({"added": f"Added {who['name']} to your friends.",
                 "already": f"{who['name']} is already on your friends list.",
                 "renamed": f"{who['name']} is already on your friends list (as {old}): the name is updated."}[got])
            return 0
        e = FL.remove(path, a.who)
        if e is None:
            raise Refuse(f"{a.who.strip()!r} is not on your friends list")
        log(f"Removed {e['name']} from your friends.")
        return 0
    except FL.BadFriends as e:
        raise Refuse(str(e))


def friends_lines(doc, path):
    """`friends list`'s words."""
    fl = FL.ordered(doc)
    if not fl:
        return ["Your friends list is empty: add a friend by their Java name with: friends add NAME",
                f"(kept in {path})"]
    return ([f"Your friends ({len(fl)}): only they can join the games you host."]
            + [f"  {e['name']}  {e['uuid']}" for e in fl] + [f"(kept in {path})"])
