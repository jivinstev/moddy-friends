"""Keep your mods (F12, docs/DECISIONS.md): the host's other mods go to friends through Modrinth, never through us.

The host: `snapshot` hashes every other enabled jar in the instance's mods/ (a disabled one ends `.disabled`, so it is
not a `.jar`) and looks them all up in ONE call, `POST /v2/version_files` (sha512). A jar Modrinth knows, listed there
for NeoForge and the host's Minecraft, and not server-only (`client_side: "unsupported"`, read in one more call,
`GET /v2/projects`), is shared by its Modrinth version id; the invitation (v2) carries those ids. Every other jar is
listed for the host, by its displayName, as one the friends add themselves: there is no server, and CurseForge needs an
API key players do not have. Nothing is uploaded anywhere.

The guest: `resolve` turns the invitation's ids back into files in ONE call, `GET /v2/versions?ids=[...]`: each
version's primary file, when the version is for NeoForge and the invitation's Minecraft, downloaded from
cdn.modrinth.com only and checked against the sha512 Modrinth gives. A version that is gone or does not fit is skipped
with a line; one mod never stops the join. A required dependency that is neither listed nor in the bundle is reported,
never added: the host's list is the truth.
"""
import hashlib, json, pathlib, re, urllib.parse

from . import bundle as B, invite as V
from .mmvu import IP, PI

LOADER = "neoforge"
KEY = "mod-"                                    # a state file entry's key: "mod-<version id>"
LOCAL_NAME_RE = re.compile(r"[A-Za-z0-9._+-]+\.jar")
NOT_FOUND, NOT_FOR, TOO_MANY = "not-found", "not-for", "too-many"


def project_of(url):
    """The Modrinth project id in a cdn.modrinth.com URL, or None."""
    m = re.match(r"https://cdn\.modrinth\.com/data/([A-Za-z0-9]{8})/versions/", url or "")
    return m.group(1) if m else None


def bundle_projects(b, mc):
    """The Modrinth projects of the bundle's own mods for Minecraft `mc` (Essential, Simple Voice Chat)."""
    pins = ((b.get("versions") or {}).get(mc) or {}).get("mods") or {}
    return {p for p in (project_of(x.get("url")) for x in pins.values()) if p}


def other_jars(mods_dir, exclude_names=(), exclude_modids=()):
    """[{"file", "sha512", "label"}] for every enabled jar in `mods_dir` that is not ours: not one of `exclude_names`
    and declaring none of `exclude_modids`. Sorted by file name; a disabled jar (`x.jar.disabled`) is not a jar."""
    d = pathlib.Path(mods_dir)
    out = []
    for p in sorted(d.iterdir()) if d.is_dir() else []:
        if not p.is_file() or not p.name.lower().endswith(".jar") or p.name in exclude_names:
            continue
        try:
            data = p.read_bytes()
        except OSError:
            continue
        try:
            ids = set(IP.jar_modids(data))
        except Exception:
            ids = set()
        if ids & set(exclude_modids):
            continue
        try:
            label = PI.display_name(data)
        except Exception:
            label = None
        out.append({"file": p.name, "sha512": hashlib.sha512(data).hexdigest(), "label": label or p.name})
    return out


def _version_ok(v):
    return (isinstance(v, dict) and isinstance(v.get("id"), str) and V.MOD_ID_RE.fullmatch(v["id"])
            and isinstance(v.get("project_id"), str) and V.MOD_ID_RE.fullmatch(v["project_id"])
            and isinstance(v.get("files"), list))


def neoforge(v):
    """A Modrinth version is for NeoForge. Its game_versions do not decide whether it is shared (F12): the host runs that
    exact file on this Minecraft, and the friend gets the identical file, checked by hash."""
    return isinstance(v.get("loaders"), list) and LOADER in v["loaders"]


MC_RE = re.compile(r"[0-9]+(\.[0-9]+)+")


def listed_note(v, mc):
    """None when Modrinth lists version `v` for Minecraft `mc`; else what it is listed for ("listed for 1.21.6")."""
    gv = [g for g in v.get("game_versions") or [] if isinstance(g, str)]
    if mc in gv:
        return None
    nums = sorted({g for g in gv if MC_RE.fullmatch(g)}, key=V.mc_key)
    if not nums:
        return "listed for other Minecraft versions"
    return "listed for " + ", ".join(nums[-3:]) if len(nums) <= 3 else "listed for " + ", ".join(nums[-3:]) + " and older"


def with_note(title, note):
    return f"{title} ({note})" if note else title


def primary_file(v):
    """A version's primary file (or its only file), or None."""
    files = [f for f in v.get("files") or [] if isinstance(f, dict)]
    prim = [f for f in files if f.get("primary") is True]
    return prim[0] if prim else (files[0] if len(files) == 1 else None)


def snapshot(mods_dir, net, mc, exclude_names=(), exclude_modids=(), exclude_projects=()):
    """The host's other mods, looked up on Modrinth. -> {"shared": [{"id", "project", "title", "file"}] (sorted by id,
    at most 300), "unshared": [{"label", "why"}], "server_only": [title], "deps": [{"mod", "needs"}] (a shared mod's
    required dependency that is neither shared nor in the bundle), "error": None | reason}. Network trouble
    is an `error` (and nothing shared), never an exception: the host's install does not depend on Modrinth."""
    res = {"shared": [], "unshared": [], "server_only": [], "deps": [], "error": None}
    jars = other_jars(mods_dir, exclude_names, exclude_modids)
    if not jars:
        return res
    try:
        found = net.modrinth("version_files", {"hashes": sorted({j["sha512"] for j in jars}), "algorithm": "sha512"})
        if not isinstance(found, dict):
            raise ValueError("Modrinth's answer is not what its API documents")
        cands = {}
        for j in jars:
            v = found.get(j["sha512"])
            if not _version_ok(v):
                res["unshared"].append({"label": j["label"], "why": NOT_FOUND})
                continue
            if v["project_id"] in exclude_projects:
                continue
            f = primary_file(v)
            if not neoforge(v) or not f or (f.get("hashes") or {}).get("sha512") != j["sha512"]:
                res["unshared"].append({"label": j["label"], "why": NOT_FOR})
                continue
            cands.setdefault(v["id"], {"id": v["id"], "project": v["project_id"], "title": j["label"], "file": j["file"],
                                       "deps": _required(v), "note": listed_note(v, mc)})
        projects = {}
        if cands:
            want = {c["project"] for c in cands.values()} | {d[0] for c in cands.values() for d in c["deps"] if d[0]}
            got = net.modrinth("projects?ids=" + ids_param(sorted(want)))
            if not isinstance(got, list):
                raise ValueError("Modrinth's answer is not what its API documents")
            projects = {p["id"]: p for p in got if isinstance(p, dict) and isinstance(p.get("id"), str)}
    except (OSError, ValueError) as e:
        return {"shared": [], "unshared": [], "server_only": [], "deps": [], "error": str(e) or e.__class__.__name__}
    shared = []
    for vid in sorted(cands):
        c = cands[vid]
        p = projects.get(c["project"]) or {}
        if isinstance(p.get("title"), str) and p["title"].strip():
            c["title"] = p["title"].strip()
        if p.get("client_side") == "unsupported":
            res["server_only"].append(c["title"])
            continue
        shared.append(c)
    res["shared"] = shared[:V.MAX_MODS]
    res["unshared"] += [{"label": c["title"], "why": TOO_MANY} for c in shared[V.MAX_MODS:]]
    res["unshared"].sort(key=lambda u: (u["why"], u["label"].lower(), u["label"]))
    res["server_only"].sort(key=lambda t: (t.lower(), t))
    have = {c["project"] for c in res["shared"]} | set(exclude_projects)
    ids = {c["id"] for c in res["shared"]}
    for c in res["shared"]:
        for pid, dvid in c["deps"]:
            if (pid and pid in have) or (dvid and dvid in ids):
                continue
            t = (projects.get(pid) or {}).get("title")
            need = t.strip() if isinstance(t, str) and t.strip() else (pid or dvid)
            if {"mod": c["title"], "needs": need} not in res["deps"]:
                res["deps"].append({"mod": c["title"], "needs": need})
    res["deps"].sort(key=lambda d: (d["mod"].lower(), d["mod"], d["needs"].lower(), d["needs"]))
    for c in res["shared"]:
        del c["deps"]
    return res


def _required(v):
    """A version's required dependencies, as (project id or None, version id or None)."""
    out = []
    for d in v.get("dependencies") or []:
        if not isinstance(d, dict) or d.get("dependency_type") != "required":
            continue
        pid, dvid = d.get("project_id"), d.get("version_id")
        pid = pid if isinstance(pid, str) and V.MOD_ID_RE.fullmatch(pid) else None
        dvid = dvid if isinstance(dvid, str) and V.MOD_ID_RE.fullmatch(dvid) else None
        if pid or dvid:
            out.append((pid, dvid))
    return out


def ids_param(ids):
    """A Modrinth `ids` query value: a compact JSON array, URL-encoded."""
    return urllib.parse.quote(json.dumps(list(ids), separators=(",", ":")), safe="")


def host_lines(res, mc):
    """What the host is told about their other mods (the command line's words; the window says the same)."""
    out = []
    if res["error"]:
        out.append(f"NOTE: Modrinth could not be reached ({res['error']}), so this invitation has only the shared set, "
                   "not your other mods. Run host again later to add them.")
        return out
    n = len(res["shared"])
    if n:
        out.append(f"Your friends get your {n} other mod{'s' if n != 1 else ''} too (from Modrinth):")
        out += [f"  + {with_note(c['title'], c.get('note'))}"
                for c in sorted(res["shared"], key=lambda c: (c["title"].lower(), c["title"]))]
    for d in res.get("deps") or []:
        out.append(f"NOTE: {d['mod']} needs {d['needs']}, which is not in your link: your friends need to add it "
                   "themselves (or add it to your game and run host again).")
    if res["server_only"]:
        out.append("Not shared, server-only on Modrinth: " + ", ".join(res["server_only"]) + ".")
    for why, words in ((NOT_FOUND, "aren't on Modrinth"),
                       (NOT_FOR, "are on Modrinth, but not as a NeoForge download"),
                       (TOO_MANY, f"are more than the {V.MAX_MODS} an invitation can carry")):
        labels = [u["label"] for u in res["unshared"] if u["why"] == why]
        if labels:
            k = len(labels)
            out.append(f"{'These' if k != 1 else 'This'} {k} mod{'s' if k != 1 else ''} "
                       f"{words if k != 1 else _singular(words)}, so your friends need to add "
                       f"{'them' if k != 1 else 'it'} themselves:")
            out += [f"  - {x}" for x in labels]
    return out


def _singular(words):
    return words.replace("aren't", "isn't").replace("are ", "is ", 1)


def local_name(filename):
    """The file name a shared mod gets in mods/: Modrinth's, with anything but letters, digits and . _ + - made `_`."""
    if not isinstance(filename, str):
        return None
    n = re.sub(r"[^A-Za-z0-9._+-]", "_", filename)
    return n if LOCAL_NAME_RE.fullmatch(n) and n.lower() != ".jar" else None


def resolve(ids, net, mc, b, taken=(), prev=None, host="your host"):
    """The invitation's mod ids -> {"specs": [file spec (core.file_specs' shape, plus "title", "optional")],
    "skipped": [line], "deps": [line], "error": None | reason}. A spec's "note" says when Modrinth lists the version for
    other Minecraft versions only ("listed for 1.21.6"): it is installed all the same (F12). `taken`: file names the bundle's files use. `prev`: the
    install's earlier state: a listed mod Modrinth cannot give now (gone, or no answer) keeps the copy installed
    earlier."""
    res = {"specs": [], "skipped": [], "deps": [], "error": None}
    if not ids:
        return res
    before = {f.get("key"): f for f in (prev or {}).get("files") or [] if str(f.get("key", "")).startswith(KEY)}
    try:
        got = net.modrinth("versions?ids=" + ids_param(ids))
        if not isinstance(got, list):
            raise ValueError("Modrinth's answer is not what its API documents")
    except (OSError, ValueError) as e:
        res["error"] = str(e) or e.__class__.__name__
        got = None
    by = {v["id"]: v for v in got or [] if _version_ok(v)}
    ours = bundle_projects(b, mc)
    listed = {v["project_id"] for v in by.values()}
    names = set(taken)
    titles = _titles(net, sorted(listed | _dep_projects(by.values()))) if by else {}
    for vid in ids:
        v = by.get(vid)
        if v is None:
            old = before.get(KEY + vid)
            if old:
                algo = "sha512" if old.get("sha512") else "sha256"
                res["specs"].append({"key": KEY + vid, "name": old["name"], "url": old["url"], "size": old.get("size"),
                                     "algo": algo, "hash": old[algo], "title": old["name"], "optional": True})
                names.add(old["name"])
                if got is not None:
                    res["skipped"].append(f"{old['name']}: Modrinth no longer has it; the copy installed earlier is kept")
            elif got is not None:
                res["skipped"].append(f"mod {vid}: Modrinth no longer has it, so it is skipped")
            continue
        title = titles.get(v["project_id"]) or v.get("name") or vid
        f = primary_file(v)
        if v["project_id"] in ours:
            res["skipped"].append(f"{title}: it is one of the shared set's own mods, so the bundle's copy is used")
            continue
        if not neoforge(v):
            res["skipped"].append(f"{title}: Modrinth does not list this version for NeoForge, so it is skipped")
            continue
        url = (f or {}).get("url") if f else None
        sha512 = ((f or {}).get("hashes") or {}).get("sha512")
        name = local_name((f or {}).get("filename"))
        if not (f and isinstance(url, str) and B.MODRINTH_URL.fullmatch(url)
                and f"/data/{v['project_id']}/versions/{vid}/" in url
                and isinstance(sha512, str) and B.HEX["sha512"].fullmatch(sha512)
                and isinstance(f.get("size"), int) and f["size"] > 0 and name):
            res["skipped"].append(f"{title}: Modrinth gives no download this installer can check, so it is skipped")
            continue
        if name in names:
            res["skipped"].append(f"{title}: another file is already named {name}, so it is skipped")
            continue
        names.add(name)
        res["specs"].append({"key": KEY + vid, "name": name, "url": url, "size": f["size"], "algo": "sha512",
                             "hash": sha512, "title": title, "optional": True, "note": listed_note(v, mc)})
    if res["error"]:
        n = len(ids)
        res["skipped"].insert(0, f"Modrinth could not be reached ({res['error']}): {host}'s {n} other mod"
                                 f"{'s' if n != 1 else ''} could not be checked; any installed before are kept. Run "
                                 "join again later.")
    have = listed | ours
    for v in sorted(by.values(), key=lambda x: x["id"]):
        if v["id"] not in ids:
            continue
        for d in v.get("dependencies") or []:
            if not isinstance(d, dict) or d.get("dependency_type") != "required":
                continue
            pid, dvid = d.get("project_id"), d.get("version_id")
            if (pid and pid in have) or (dvid and dvid in ids):
                continue
            need = titles.get(pid) or pid or dvid or "a mod"
            line = (f"{titles.get(v['project_id']) or v.get('name') or v['id']} needs {need}, which is not in {host}'s "
                    f"list: it is not added automatically (ask {host}, or add it yourself)")
            if line not in res["deps"]:
                res["deps"].append(line)
    return res


def _dep_projects(versions):
    return {d["project_id"] for v in versions for d in v.get("dependencies") or []
            if isinstance(d, dict) and d.get("dependency_type") == "required" and isinstance(d.get("project_id"), str)
            and V.MOD_ID_RE.fullmatch(d["project_id"])}


def _titles(net, projects):
    """{project id: title}, in one call; {} when Modrinth does not answer (names then fall back)."""
    if not projects:
        return {}
    try:
        got = net.modrinth("projects?ids=" + ids_param(projects))
    except (OSError, ValueError):
        return {}
    return {p["id"]: p["title"].strip() for p in got or [] if isinstance(p, dict) and isinstance(p.get("id"), str)
            and isinstance(p.get("title"), str) and p["title"].strip()} if isinstance(got, list) else {}
