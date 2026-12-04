"""The state file, `.moddy-friends.json` in an instance's game folder: what this installer put there, so that repair
and uninstall touch only that.

    {"schema": 1, "tool": "moddy-friends", "role": "host" | "guest", "bundle": id, "mc", "neoforge",
     "host": {"name", "uuid"}, "moddy": version | null, "worlds": [...], "mods": [Modrinth version id, ...],
     "profile": launcher profile id | null,
     "files": [{"key", "name", "path": "mods/<name>", "url", "size", "sha256", "sha512"?, "ours": bool}],
     "replaced": [{"name", "sha256", "modids"}],
     "config": [{"path", "kind", "created", "sha256"}]}

`config`: the settings files it wrote or changed (moddy_friends/configs.py): a host's e4all and AutoModpack files, and
on both sides AutoModpack's client.conf. A state file written before it has none, or (a friend's) no client.conf entry.

`replaced` lists the jars this installer moved from mods/ to mods-replaced/ (another copy of a mod it installs), so
that uninstall can put them back. A state file written before it existed has no `replaced` key: uninstall then says it
has no record, and puts nothing back.

`mods` (F12, retired): the host's other mods an older installer's invitation shared (host), or that invitation's list
(guest). This installer no longer writes it (AutoModpack brings the host's mods now, F17), but still reads it. A
guest's shared mods are in `files` with the key `mod-<version id>`, so repair and uninstall cover them like any other
file. `mod_notes` ({version id: "listed for 1.21.6"}) marks a shared mod whose Modrinth listing
does not name this Minecraft: it is shared all the same, because the host runs that exact file here.

`ours: false` marks a file that was already there, byte for byte, before this installer ran (the host's own copy of
a pinned jar): repair keeps it in place, uninstall leaves it.
"""
import json, os, pathlib, re

from . import bundle as B, configs as C

NAME = ".moddy-friends.json"
SCHEMA = 1


class BadState(Exception):
    pass


def path(game_dir):
    return pathlib.Path(game_dir) / NAME


def read(game_dir):
    p = path(game_dir)
    if not p.is_file():
        return None
    try:
        s = json.loads(p.read_text(encoding="utf-8"))
    except ValueError:
        raise BadState(f"{p} is not readable JSON: move it away and run the installer again")
    if not isinstance(s, dict) or s.get("tool") != "moddy-friends":
        raise BadState(f"{p} was not written by this installer")
    if s.get("schema") != SCHEMA:
        raise BadState(f"{p} is schema {s.get('schema')!r}; this installer reads {SCHEMA} (a newer installer wrote it?)")
    for f in s.get("files") or []:
        check_file(f, p)
    rep = s.get("replaced")
    if rep is not None:
        if not isinstance(rep, list):
            raise BadState(f"{p}: `replaced` is not a list")
        for r in rep:
            if not (isinstance(r, dict) and isinstance(r.get("name"), str) and re.fullmatch(r"[^/\\:]+\.jar", r["name"])
                    and r["name"] not in (".jar",) and isinstance(r.get("sha256"), str)
                    and B.HEX["sha256"].fullmatch(r["sha256"])):
                raise BadState(f"{p}: a replaced-jar entry is not one this installer writes ({str(r)[:120]})")
    cfg = s.get("config")
    if cfg is not None:
        if not isinstance(cfg, list):
            raise BadState(f"{p}: `config` is not a list")
        for c in cfg:
            if not C.check_entry(c):
                raise BadState(f"{p}: a settings entry is not one this installer writes ({str(c)[:120]})")
    return s


def check_file(f, where):
    """A file entry is trusted only as far as this checks: a jar name in mods/, a URL of a provider the installer
    trusts, and a hash."""
    ok = (isinstance(f, dict) and isinstance(f.get("name"), str) and re.fullmatch(r"[\w.+-]+\.jar", f["name"])
          and f.get("path") == "mods/" + f["name"] and isinstance(f.get("sha256"), str)
          and B.HEX["sha256"].fullmatch(f["sha256"]) and isinstance(f.get("url"), str))
    if ok:
        m = B.GITHUB_URL.fullmatch(f["url"])
        ok = bool(B.MODRINTH_URL.fullmatch(f["url"]) or (m and m.group(1) in B.TRUSTED_REPOS + (B.FRIENDS_REPO,)))
    if ok and "sha512" in f:
        ok = isinstance(f["sha512"], str) and bool(B.HEX["sha512"].fullmatch(f["sha512"]))
    if not ok:
        raise BadState(f"{where}: a file entry is not one this installer writes ({str(f)[:120]})")


def write(game_dir, s):
    s = {**s, "schema": SCHEMA, "tool": "moddy-friends"}
    p = path(game_dir)
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_name(p.name + ".part")
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(s, indent=2, sort_keys=True) + "\n")
    os.replace(tmp, p)
