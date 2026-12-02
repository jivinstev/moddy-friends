"""The host's NeoForge instances: where they are, which launcher made them, their Minecraft and NeoForge versions.

Read only: nothing here writes a launcher's files. The launchers' folders come from the vendored find-minecraft;
how each launcher records an instance's versions:
  * official launcher: launcher_profiles.json, a profile whose lastVersionId is `neoforge-<version>`;
  * Prism / MultiMC:   <instance>/mmc-pack.json, components net.minecraft and net.neoforged;
  * Modrinth App:      <profile>/profile.json (older versions), else the app's app.db (read-only), table profiles;
  * CurseForge:        <instance>/minecraftinstance.json, gameVersion and baseModLoader.name `neoforge-<version>`.
"""
import json, os, pathlib, re, sqlite3

from .mmvu import FM


def mc_of_neo(neo):
    """NeoForge version -> its Minecraft version: 21.8.57 -> 1.21.8, 21.11.48 -> 1.21.11, 26.1.2.130 -> 26.1.2,
    26.3.0.119 -> 26.3."""
    p = re.split(r"[.-]", neo or "")
    if len(p) < 3 or not all(x.isdigit() for x in p[:3]):
        return None
    if int(p[0]) < 26:
        return f"1.{p[0]}" + (f".{p[1]}" if p[1] != "0" else "")
    return ".".join(p[:3]) if p[2] != "0" else ".".join(p[:2])


def _read_json(p):
    try:
        return json.loads(pathlib.Path(p).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _inst(launcher, name, game_dir, mc, neo, profile=None):
    return {"launcher": launcher, "name": name, "game_dir": pathlib.Path(game_dir), "mc": mc, "neoforge": neo,
            "profile": profile}


def official(mcdir):
    """NeoForge profiles of the official launcher in `mcdir`."""
    mcdir = pathlib.Path(mcdir)
    d = _read_json(mcdir / "launcher_profiles.json") or {}
    out = []
    for k, p in sorted((d.get("profiles") or {}).items()):
        vid = str(p.get("lastVersionId") or "")
        if not vid.startswith("neoforge-"):
            continue
        neo = vid[len("neoforge-"):]
        vj = _read_json(mcdir / "versions" / vid / f"{vid}.json") or {}
        mc = vj.get("inheritsFrom") or mc_of_neo(neo)
        out.append(_inst("Minecraft Launcher", p.get("name") or k, p.get("gameDir") or mcdir, mc, neo, k))
    return out


def prism(inst, launcher="Prism"):
    inst = pathlib.Path(inst)
    pack = _read_json(inst / "mmc-pack.json")
    if not pack:
        return None
    mc = neo = None
    for c in pack.get("components") or []:
        if c.get("uid") == "net.minecraft":
            mc = c.get("version")
        elif c.get("uid") == "net.neoforged":
            neo = c.get("version")
    if not neo:
        return None
    game = inst / ".minecraft"
    if not game.is_dir() and (inst / "minecraft").is_dir():
        game = inst / "minecraft"
    cfg = inst / "instance.cfg"
    name = inst.name
    try:
        m = re.search(r"(?m)^name=(.+)$", cfg.read_text(encoding="utf-8"))
        name = m.group(1).strip() if m else name
    except OSError:
        pass
    return _inst(launcher, name, game, mc or mc_of_neo(neo), neo)


def curseforge(inst):
    inst = pathlib.Path(inst)
    d = _read_json(inst / "minecraftinstance.json")
    if not d:
        return None
    loader = str((d.get("baseModLoader") or {}).get("name") or "")
    if not loader.startswith("neoforge-"):
        return None
    neo = loader[len("neoforge-"):]
    return _inst("CurseForge", d.get("name") or inst.name, inst, d.get("gameVersion") or mc_of_neo(neo), neo)


def modrinth_json(prof):
    prof = pathlib.Path(prof)
    d = _read_json(prof / "profile.json")
    if not d:
        return None
    meta = d.get("metadata", d)
    if str(meta.get("loader", "")).lower() != "neoforge":
        return None
    neo = meta.get("loader_version")
    if isinstance(neo, dict):
        neo = neo.get("id")
    return _inst("Modrinth App", meta.get("name") or prof.name, prof, meta.get("game_version") or mc_of_neo(neo), neo)


def modrinth_db(app_dir):
    """The Modrinth App's own list (app.db), opened read-only."""
    db = pathlib.Path(app_dir) / "app.db"
    if not db.is_file():
        return []
    out = []
    try:
        con = sqlite3.connect(db.resolve().as_uri() + "?mode=ro", uri=True)
        try:
            rows = con.execute("SELECT path, name, game_version, mod_loader, mod_loader_version FROM profiles").fetchall()
        finally:
            con.close()
    except sqlite3.Error:
        return []
    for path, name, mc, loader, neo in sorted(rows, key=lambda r: str(r[0])):
        if str(loader).lower() == "neoforge" and path:
            out.append(_inst("Modrinth App", name or path, pathlib.Path(app_dir) / "profiles" / path, mc or mc_of_neo(neo), neo))
    return out


def discover(mcdir=None, roots=None):
    """Every NeoForge instance found. `roots`: [(launcher, folder whose children are instances)] (default: the
    vendored find-minecraft's list for this platform)."""
    mcdir = pathlib.Path(mcdir) if mcdir else FM.official_default()
    out, seen = [], set()

    def add(i):
        if not i or not i.get("neoforge"):
            return
        key = os.path.normcase(os.path.realpath(str(i["game_dir"])))
        if key not in seen:
            seen.add(key)
            out.append(i)

    for i in official(mcdir):
        add(i)
    for launcher, root in (FM.launcher_instance_roots() if roots is None else roots):
        root = pathlib.Path(root)
        if not root.is_dir():
            continue
        if launcher == "Modrinth App":
            for i in modrinth_db(root.parent):
                add(i)
        for inst in sorted(p for p in root.iterdir() if p.is_dir()):
            if launcher in ("Prism", "MultiMC"):
                add(prism(inst, launcher))
            elif launcher == "Modrinth App":
                add(modrinth_json(inst))
            elif launcher == "CurseForge":
                add(curseforge(inst))
    return out


def identify(folder, mcdir=None, roots=None):
    """--instance FOLDER: the instance it is (its game folder, or for Prism/MultiMC the instance folder), or None."""
    p = pathlib.Path(folder).expanduser()
    if not p.is_dir():
        return None
    for cand in (p, p.parent):
        i = prism(cand)
        if i and (cand == p or i["game_dir"].resolve() == p.resolve()):
            return i
    i = curseforge(p) or modrinth_json(p)
    if i:
        return i
    if p.parent.name == "profiles":
        for i in modrinth_db(p.parent.parent):
            if i["game_dir"].resolve() == p.resolve():
                return i
    for i in discover(mcdir, roots):
        if i["game_dir"].resolve() == p.resolve():
            return i
    return None


def describe(i):
    return f"{i['name']}  ({i['launcher']}; Minecraft {i['mc']}, NeoForge {i['neoforge']}; {i['game_dir']})"
