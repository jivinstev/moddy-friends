"""The invitation, formats v1 and v2 (docs/DECISIONS.md, "Invitation format"): the contract with the website.

    https://www.moddythewishwatch.com/friends/join#i=<code>

<code> is the unpadded base64url encoding of a UTF-8 JSON object: at most 1024 characters for v1, 8192 for v2. v2 is
v1 plus `mods`, the Modrinth version ids of the host's other mods (F12, "Keep your mods"): a host with no other mods to
share still gets a v1 code, which every installer reads. An invitation is untrusted input: every field is checked
against a pattern, an enum or the bundle it names, and nothing in it is ever used as a URL, a path or a command.

Checking happens in two steps: `decode` (the shape: everything that can be checked without the bundle) and
`check_against_bundle` (mc, neo and moddy against the bundle the invitation names).
"""
import base64, json, re

JOIN_URL = "https://www.moddythewishwatch.com/friends/join#i="
MAX_CODE = 8192            # any code (v2's limit)
MAX_CODE_V1 = 1024         # a v1 code
MAX_MODS = 300
VERSIONS = (1, 2)
WORLDS = ("isle", "arena")

NAME_RE = re.compile(r"[A-Za-z0-9_]{3,16}")
UUID_RE = re.compile(r"[0-9a-f]{32}")
# The v1 rule for `neo` (docs/DECISIONS.md): three numbers (21.8.57) or four (NeoForge for Minecraft 26.x: 26.3.0.117).
NEO_RE = re.compile(r"[0-9]+(\.[0-9]+){2,3}(-beta)?")
BUNDLE_RE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}\.[0-9]+")
MODDY_RE = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+")
CODE_RE = re.compile(r"[A-Za-z0-9_-]+")
MOD_ID_RE = re.compile(r"[A-Za-z0-9]{8}")       # a Modrinth version id


class BadInvite(Exception):
    """An invitation this installer refuses, with the reason in words a player can act on."""


def _no_dupes(pairs):
    seen = {}
    for k, v in pairs:
        if k in seen:
            raise BadInvite(f"the invitation names {k!r} twice")
        seen[k] = v
    return seen


def code_from(text):
    """The code from what a player pasted: the code itself, or the whole invitation link (only the part after
    `#i=` is read; the link is never opened)."""
    t = (text or "").strip()
    if "#i=" in t:
        t = t.split("#i=", 1)[1]
    return t


def neo_fits(neo):
    return isinstance(neo, str) and bool(NEO_RE.fullmatch(neo))


def encode(inv):
    """A checked invitation dict -> its code: v2 when it lists mods, else v1. Refuses anything `decode` would refuse."""
    mods = list(inv.get("mods") or [])
    out = {"v": 2 if mods else 1, "host": {"name": inv["host"]["name"], "uuid": inv["host"]["uuid"]}, "mc": inv["mc"],
           "neo": inv["neo"], "bundle": inv["bundle"], "moddy": inv.get("moddy"), "worlds": list(inv.get("worlds") or [])}
    if mods:
        out["mods"] = mods
    raw = json.dumps(out, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    code = base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")
    decode(code)            # the same rules both ways: never hand out a code the installer itself would refuse
    return code


def link(code):
    return JOIN_URL + code


def decode(text):
    """Code (or link) -> the invitation dict, checked for shape. Raises BadInvite."""
    code = code_from(text)
    if not code:
        raise BadInvite("no invitation code given")
    if len(code) > MAX_CODE:
        raise BadInvite(f"the invitation code is {len(code)} characters long; an invitation is at most {MAX_CODE}")
    if not CODE_RE.fullmatch(code):
        raise BadInvite("the invitation code has characters an invitation never has (copy the whole code, or the whole link)")
    if len(code) % 4 == 1:
        raise BadInvite("the invitation code is cut short (copy the whole code, or the whole link)")
    try:
        raw = base64.urlsafe_b64decode(code + "=" * (-len(code) % 4))
        text_ = raw.decode("utf-8")
        d = json.loads(text_, object_pairs_hook=_no_dupes)
    except BadInvite:
        raise
    except (ValueError, UnicodeDecodeError, RecursionError):
        raise BadInvite("this is not an invitation code (it does not decode); copy the whole code, or the whole link")
    if not isinstance(d, dict):
        raise BadInvite("this is not an invitation")
    if "v" not in d:
        raise BadInvite("this is not an invitation (it has no format version)")
    if type(d["v"]) is not int or d["v"] not in VERSIONS:
        raise BadInvite("this invitation needs a newer installer")
    if d["v"] == 1 and len(code) > MAX_CODE_V1:
        raise BadInvite(f"the invitation code is {len(code)} characters long; an invitation of format 1 is at most "
                        f"{MAX_CODE_V1}")
    host = d.get("host")
    if not isinstance(host, dict):
        raise BadInvite("the invitation names no host")
    name, uuid = host.get("name"), host.get("uuid")
    if not (isinstance(name, str) and NAME_RE.fullmatch(name)):
        raise BadInvite("the invitation's host name is not a Java Edition name (3-16 letters, digits or _)")
    if not (isinstance(uuid, str) and UUID_RE.fullmatch(uuid)):
        raise BadInvite("the invitation's host id is not a Java account id (32 lowercase hex digits)")
    mc = d.get("mc")
    if not (isinstance(mc, str) and 0 < len(mc) <= 16 and re.fullmatch(r"[0-9]+(\.[0-9]+)+", mc)):
        raise BadInvite("the invitation names no Minecraft version")
    neo = d.get("neo")
    if not neo_fits(neo):
        raise BadInvite("the invitation's NeoForge version is not one an invitation can name")
    bundle = d.get("bundle")
    if not (isinstance(bundle, str) and BUNDLE_RE.fullmatch(bundle)):
        raise BadInvite("the invitation's bundle id is not a bundle id")
    if "moddy" not in d:
        raise BadInvite("the invitation does not say whether Moddy is in it")
    moddy = d["moddy"]
    if moddy is not None and not (isinstance(moddy, str) and MODDY_RE.fullmatch(moddy)):
        raise BadInvite("the invitation's Moddy version is not a version")
    worlds = d.get("worlds", [])
    if not isinstance(worlds, list) or any(not isinstance(w, str) for w in worlds):
        raise BadInvite("the invitation's worlds are not a list of world names")
    if any(w not in WORLDS for w in worlds):
        raise BadInvite(f"the invitation names a world this installer does not know (it knows {', '.join(WORLDS)})")
    if len(set(worlds)) != len(worlds):
        raise BadInvite("the invitation names a world twice")
    if worlds and moddy is None:
        raise BadInvite("the invitation names Moddy worlds without Moddy")
    out = {"v": d["v"], "host": {"name": name, "uuid": uuid}, "mc": mc, "neo": neo, "bundle": bundle, "moddy": moddy,
           "worlds": [w for w in WORLDS if w in worlds]}
    if d["v"] == 2:
        out["mods"] = check_mods(d.get("mods"))
    return out


def check_mods(mods):
    """v2's `mods`: 1 to 300 Modrinth version ids, each exactly 8 letters or digits, in sorted order, no repeats."""
    if not isinstance(mods, list) or any(not isinstance(m, str) for m in mods):
        raise BadInvite("the invitation's mods are not a list of Modrinth version ids")
    if not mods:
        raise BadInvite("the invitation's mod list is empty (an invitation without mods is format 1)")
    if len(mods) > MAX_MODS:
        raise BadInvite(f"the invitation lists {len(mods)} mods; an invitation lists at most {MAX_MODS}")
    if any(not MOD_ID_RE.fullmatch(m) for m in mods):
        raise BadInvite("the invitation names a mod that is not a Modrinth version id (8 letters or digits)")
    if len(set(mods)) != len(mods):
        raise BadInvite("the invitation names a mod twice")
    if mods != sorted(mods):
        raise BadInvite("the invitation's mods are not in order (a changed invitation?)")
    return list(mods)


def check_against_bundle(inv, bundle):
    """The rules that need the bundle: mc is one it lists, neo is the one it lists for mc, moddy a release it pins for
    mc, and each world one it pins. Raises BadInvite."""
    vs = bundle["versions"]
    if inv["mc"] not in vs:
        raise BadInvite(f"Minecraft {inv['mc']} is not supported: {why_unsupported(bundle, inv['mc'])}. "
                        f"Bundle {bundle['id']} covers {', '.join(sorted_mc(vs))}")
    v = vs[inv["mc"]]
    if inv["neo"] != v["neoforge"]:
        raise BadInvite(f"bundle {bundle['id']} pins NeoForge {v['neoforge']} for Minecraft {inv['mc']}, "
                        f"not {inv['neo']}")
    if inv["moddy"] is not None:
        if moddy_release(bundle, inv["mc"], inv["moddy"]) is None:
            raise BadInvite(f"Moddy {inv['moddy']} is not a Moddy release bundle {bundle['id']} pins for Minecraft {inv['mc']}")
        for w in inv["worlds"]:
            if world_release(bundle, inv["mc"], w) is None:
                raise BadInvite(f"bundle {bundle['id']} pins no Moddy Worlds {w} for Minecraft {inv['mc']}")
            need = world_needs_newer(bundle, inv["mc"], w, inv["moddy"])
            if need:
                raise BadInvite(f"Moddy Worlds {w} {world_release(bundle, inv['mc'], w)['version']} needs Moddy {need} "
                                f"or newer, and this invitation has Moddy {inv['moddy']}: the game would refuse to start")


FLOOR = "1.21.1"            # the oldest Minecraft any bundle considers (tools/pin-bundle.py)


def why_unsupported(bundle, mc):
    """Why bundle `bundle` does not cover Minecraft `mc`, in words for a player: the bundle's own recorded reason
    (`unsupported`, written by the pin run), with the version added where the reason names NeoForge ("no Essential
    build for NeoForge 1.21.10"); else older than every candidate, or not in this bundle at all."""
    r = (bundle.get("unsupported") or {}).get(mc)
    if r:
        return f"{r} {mc}" if r.endswith("for NeoForge") else r
    if re.fullmatch(r"[0-9]+(\.[0-9]+)+", mc or "") and mc_key(mc) < mc_key(FLOOR):
        return f"Minecraft before {FLOOR} is not supported"
    return "not in this bundle (a newer installer may support it)"


def mc_key(mc):
    return [int(x) for x in mc.split(".")]


def sorted_mc(vs):
    return sorted(vs, key=mc_key)


def moddy_release(bundle, mc, version):
    m = (bundle["versions"].get(mc) or {}).get("moddy") or {}
    for kind in ("release", "prerelease", "unknown"):
        r = m.get(kind)
        if r and r["version"] == version:
            return r
    return None


def version_key(v):
    return tuple(int(x) for x in v.split("."))


def world_needs_newer(bundle, mc, world, moddy):
    """The Moddy version world `world` needs when `moddy` is older than it, else None. A world's `requires_core` is the
    Moddy its build pinned, and a Moddy Worlds jar declares that version as its lowest (`[1.0.12,)` in its
    neoforge.mods.toml): NeoForge refuses to load the world, and so the game, with an older Moddy."""
    need = (world_release(bundle, mc, world) or {}).get("requires_core")
    return need if need and moddy and version_key(moddy) < version_key(need) else None


def world_release(bundle, mc, world):
    """The world's full release; else the pin whose full/pre-release flag the pin run could not read ("unknown")."""
    w = ((bundle["versions"].get(mc) or {}).get("worlds") or {}).get(world) or {}
    return w.get("release") or w.get("unknown")
