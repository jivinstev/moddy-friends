"""The pinned multiplayer bundle: one file per pin run, covering every supported Minecraft version (F9).

    bundles/<YYYY-MM-DD>.<n>.json            (written by tools/pin-bundle.py)
    bundle-<id>.json                          (the same file, as an asset of this repository's releases)

Shape (schema 1):

    {"schema": 1, "id": "2026-12-02.1",
     "repositories": {"moddy": "OWNER/REPO", "worlds": "OWNER/REPO"},
     "mods": {"e4all": {"name", "modrinth": slug}, "voicechat": {...},
              "automodpack": {"name", "modrinth": slug, "version": "5.0.0-rc.7", "why": "..."},
              "moddyfriends": {"name", "github": "jivinstev/moddy-friends", "enabled": false, "why": "..."}},
     "versions": {"<mc>": {"neoforge": "<version>", "neoforge_from": "<where it came from>",
                           "mods": {"<key>": {"channel", "version_id", "version_number", "filename", "size",
                                              "sha512", "url"}},
                           "moddy": null | {"release": PIN | null, "prerelease": PIN | null, "unknown": PIN | null},
                           "worlds": null | {"isle": {"release", "prerelease", "unknown"}, "arena": {...}}}}}
    PIN = {"version", "tag", "asset", "url", "sha256", "size", "sha256_source"} (+ "requires_core" for a world)
    sha256_source: "github-digest", "sha256sums" or "computed" (the pin run downloaded the jar and hashed it).
    unknown: the newest release whose full/pre-release flag the pin run could not read (GitHub's API and the release
    page both unreachable); the installer never offers it as Moddy by default, and uses it for a world only when the
    world has no known full release (saying so).

Since 2026-12-02.2 two more top-level keys (an older bundle has neither, and is still read):

    "unsupported": {"<mc>": "<reason>"}   every candidate release version (1.21.1 and up, Modrinth's list) the pin run
                                          left out, with why: "no e4all build for NeoForge", "no AutoModpack
                                          5.0.0-rc.7 build for NeoForge", ... (a reason ending "for NeoForge" reads with the
                                          version after it)
    "summary": {"supported": "1.21.1, 1.21.4, ...",            for the website and the README: derived from the
                "unsupported": {"<reason>": ["<mc>", ...]},    rest of the file by summarize(), and refused when it
                "without_moddy": ["<mc>", ...]}                 says anything else

`moddy: null` means Moddy has no release for that Minecraft version; `worlds: null` that the run did not pin them.
Since 2026-12-05.2 a top-level `beta_only` (F24; an older bundle has none, and is still read):

    "beta_only": ["<mc>", ...]   oldest first: the Minecraft versions NeoForge only ever had a beta (test) release for.
                                 Never offered (in neither `versions` nor `solo`, and left out of the summary); a game
                                 already on one is shown greyed with beta_only_line() and cannot be picked. Each is
                                 usually also in `unsupported`, with a reason an older installer can show.

A mod with `"enabled": false` is a reserved slot that nothing installs (Moddy Friends until its first release).
A mod comes from Modrinth (`modrinth`: its slug) or from this repository's GitHub releases (`github`); `version` pins
one version for every Minecraft version, and `why` says why a pin or a slot is the way it is.

A Modrinth mod's pin per Minecraft version is {"channel", "version_id", "version_number", "filename", "size",
"sha512", "url"} (the url on cdn.modrinth.com). An enabled GitHub mod's (since 2026-12-04.2, Moddy Friends) is

    {"tag": "moddyfriends-0.1.0-mc1.21.8", "version_number": "0.1.0", "filename": "<the release asset>",
     "url": "https://github.com/jivinstev/moddy-friends/releases/download/<tag>/<asset>", "size", "sha512",
     "prerelease": false | true}

A pin with "prerelease": true is allowed only in an INTERIM bundle, one that says so in a top-level
`"interim": "<why>"` (F21: the interim 1.21.8 release, until the version ladder's full releases replace it).

Two kinds of install (#22), recorded separately. `versions` is PLAY WITH FRIENDS (host and join): a Minecraft version
there has every multiplayer mod pinned. Since 2026-12-05.1 a top-level `solo` is JUST MODDY (NeoForge and Moddy only):

    "solo": {"<mc>": {"neoforge": "<version>", "neoforge_from": "<where it came from>", "moddy": PIN}}

one entry per Minecraft version where Moddy has a FULL release (PIN, its newest) and NeoForge is pinned, friends or
not. A version in both is the same install on both sides: the same NeoForge, and `moddy` is that version's
`versions.<mc>.moddy.release`; and every version of `versions` with a full Moddy release is in `solo`. An older bundle
has no `solo` (and is still read): Just Moddy is then offered where its `versions` pin a full Moddy release
(solo_versions()). Old installers ignore the key, so a new bundle still reads in them.

The transport: bundles up to 2026-12-02.2 carry Essential (`essential`, F2), later ones e4all (`e4all`, F13) and
AutoModpack (F17). Both shapes are read, so an invitation naming an older bundle still installs what it pinned.
Every URL is checked against the providers this installer trusts, whatever the file says.

Where a bundle lives once committed (F27): every bundle is published as bundle-<id>.json on this repository's rolling
release `bundles` (a pre-release, never the latest), next to current.json, the bundle host and Just Moddy install from.
The installer reads them by plain github.com download (CURRENT_URL, DOWNLOADS), never through the API, and carries no
bundle of its own. A bundle whose `schema` is newer than SCHEMA is refused with newer_schema_line(): the player
downloads the newest installer. tools/follow.py publishes them.
"""
import json, pathlib, re, urllib.parse

from . import invite

SCHEMA = 1
FRIENDS_REPO = "jivinstev/moddy-friends"
BUNDLES_TAG = "bundles"                   # the rolling release every bundle is published on (F27)
DOWNLOADS = f"https://github.com/{FRIENDS_REPO}/releases/download/{BUNDLES_TAG}/"
CURRENT_URL = DOWNLOADS + "current.json"
INSTALLER_PAGE = "www.moddythewishwatch.com/friends"
TRUSTED_REPOS = ("jivinstev/ModdyTheWishWatch", "jivinstev/Moddy-Worlds")
MODRINTH_URL = re.compile(r"https://cdn\.modrinth\.com/data/[A-Za-z0-9]{8}/versions/[A-Za-z0-9]{8}/[A-Za-z0-9._+%-]+")
GITHUB_URL = re.compile(r"https://github\.com/([\w.-]+/[\w.-]+)/releases/download/([\w.+-]+)/([\w.%+-]+)")
INTERIM = re.compile(r"[A-Za-z0-9 .,;:()'#/+-]{3,200}")
HEX = {"sha256": re.compile(r"[0-9a-f]{64}"), "sha512": re.compile(r"[0-9a-f]{128}")}
CHANNELS = ("release", "beta")
SLOTS = ("release", "prerelease", "unknown")      # unknown: the pin run could not tell full from pre-release
SHA_SOURCES = ("github-digest", "sha256sums", "computed")
REQUIRED_MODS = ("voicechat",)
TRANSPORTS = ("essential", "e4all")       # one of them, enabled: the older bundles' and the current
ROOT = pathlib.Path(__file__).resolve().parent.parent
LOCAL_DIR = ROOT / "bundles"


class BadBundle(Exception):
    pass


def _need(cond, where, what):
    if not cond:
        raise BadBundle(f"bundle {where}: {what}")


def _check_mod_jar(p, where, mod_id):
    """Moddy's and each Moddy World's jar is named for its mod id (<id>-<version>+mc<mc>.jar): the host's AutoModpack
    leaves mods/<id>-*.jar out of the friends' pack and every player pins <id> (F29; Bundle.java checkModJar)."""
    _need(isinstance(p.get("asset"), str) and p["asset"].startswith(mod_id + "-"), where,
          f"asset is not named {mod_id}-<version>")


def _check_github_pin(p, where, repo):
    _need(isinstance(p, dict), where, "not an object")
    for k in ("version", "tag", "asset", "url", "sha256"):
        _need(isinstance(p.get(k), str), where, f"no {k}")
    _need(isinstance(p.get("size"), int) and p["size"] > 0, where, "no size")
    _need(HEX["sha256"].fullmatch(p["sha256"]), where, "sha256 is not 64 hex digits")
    m = GITHUB_URL.fullmatch(p["url"])
    _need(m and m.group(1) == repo and repo in TRUSTED_REPOS, where, f"url is not a release asset of {repo}")
    _need(m.group(2) == p["tag"] and urllib.parse.unquote(m.group(3)) == p["asset"], where,
          "url does not match tag and asset")
    _need(invite.MODDY_RE.fullmatch(p["version"]), where, "version is not X.Y.Z")
    _need(p.get("sha256_source", "github-digest") in SHA_SOURCES, where, "sha256_source is not one this installer knows")
    if "requires_core" in p:
        _need(p["requires_core"] is None or invite.MODDY_RE.fullmatch(str(p["requires_core"])), where, "bad requires_core")


def _check_github_mod_pin(p, where, repo, b, key, mc):
    """A pin of mod `key` from this repository's own releases (Moddy Friends) for Minecraft `mc`: a release asset of
    `repo` at the tag <key>-<version_number>-mc<mc> (Port CI's naming); a pre-release only in an interim bundle."""
    m = GITHUB_URL.fullmatch(p["url"])
    _need(m and m.group(1) == repo == FRIENDS_REPO, where, f"url is not a release asset of {FRIENDS_REPO}")
    _need(m.group(2) == p["tag"] and urllib.parse.unquote(m.group(3)) == p["filename"], where,
          "url does not match tag and filename")
    _need(invite.MODDY_RE.fullmatch(p["version_number"]) and p["tag"] == f"{key}-{p['version_number']}-mc{mc}", where,
          f"version_number is not X.Y.Z, or the tag is not {key}-<version_number>-mc{mc}")
    _need(isinstance(p.get("prerelease"), bool), where, "prerelease is not true/false")
    _need(not p["prerelease"] or isinstance(b.get("interim"), str), where,
          "a pre-release is pinned, and the bundle is not an interim one (no `interim`)")


def validate(b):
    """Raises BadBundle on anything off the schema. -> b."""
    _need(isinstance(b, dict), "", "not an object")
    if type(b.get("schema")) is int and b["schema"] > SCHEMA:
        raise BadBundle(newer_schema_line(b["schema"]))
    _need(b.get("schema") == SCHEMA, "", f"schema {b.get('schema')!r}, this installer reads {SCHEMA}")
    _need(isinstance(b.get("id"), str) and invite.BUNDLE_RE.fullmatch(b["id"]), "", "id is not YYYY-MM-DD.N")
    repos = b.get("repositories")
    _need(isinstance(repos, dict) and repos.get("moddy") in TRUSTED_REPOS and repos.get("worlds") in TRUSTED_REPOS,
          "repositories", "not the repositories this installer trusts")
    mods = b.get("mods")
    _need(isinstance(mods, dict), "mods", "not an object")
    for k in REQUIRED_MODS:
        _need(k in mods and isinstance(mods[k], dict) and mods[k].get("enabled", True) is True, f"mods.{k}",
              "missing or disabled")
    _need(sum(1 for k in TRANSPORTS if isinstance(mods.get(k), dict) and mods[k].get("enabled", True) is True) == 1,
          "mods", "not exactly one transport (essential or e4all)")
    for k, m in mods.items():
        _need(re.fullmatch(r"[a-z0-9_]+", k) and isinstance(m, dict), f"mods.{k}", "bad entry")
        _need(isinstance(m.get("name"), str), f"mods.{k}", "no name")
        _need(isinstance(m.get("modrinth"), str) != ("github" in m), f"mods.{k}", "not one provider (modrinth or github)")
        _need(m.get("github", FRIENDS_REPO) == FRIENDS_REPO, f"mods.{k}", "github is not this installer's repository")
        _need(m.get("enabled", True) in (True, False), f"mods.{k}", "enabled is not true/false")
        for f in ("why", "version"):
            _need(f not in m or isinstance(m[f], str), f"mods.{k}", f"{f} is not text")
    vs = b.get("versions")
    _need(isinstance(vs, dict) and vs, "versions", "empty")
    for mc, v in vs.items():
        w = f"versions.{mc}"
        _need(re.fullmatch(r"[0-9]+(\.[0-9]+)+", mc) and isinstance(v, dict), w, "bad entry")
        _need(isinstance(v.get("neoforge"), str) and re.fullmatch(r"[0-9]+(\.[0-9]+){2,3}(-beta)?", v["neoforge"]),
              w, "no NeoForge version")
        vm = v.get("mods")
        _need(isinstance(vm, dict), w, "no mods")
        for k, m in mods.items():
            if m.get("enabled", True):
                _need(k in vm, w, f"no pin for {k}")
            else:
                _need(k not in vm, w, f"{k} is a disabled slot but has a pin")
        for k, p in vm.items():
            pw = f"{w}.mods.{k}"
            _need(k in mods and isinstance(p, dict), pw, "not a mod of this bundle")
            github = "github" in mods[k]
            for f in ("tag", "version_number", "filename", "url", "sha512") if github else \
                     ("version_id", "version_number", "filename", "url", "sha512"):
                _need(isinstance(p.get(f), str) and p[f], pw, f"no {f}")
            _need(isinstance(p.get("size"), int) and not isinstance(p["size"], bool) and p["size"] > 0, pw, "no size")
            _need(HEX["sha512"].fullmatch(p["sha512"]), pw, "sha512 is not 128 hex digits")
            _need(re.fullmatch(r"[\w.+-]+\.jar", p["filename"]), pw, "filename is not a jar name")
            if github:
                _check_github_mod_pin(p, pw, mods[k]["github"], b, k, mc)
            else:
                _need(p.get("channel") in CHANNELS, pw, "channel is not release or beta")
                _need(MODRINTH_URL.fullmatch(p["url"]), pw, "url is not on cdn.modrinth.com")
        md = v.get("moddy")
        if md is not None:
            _need(isinstance(md, dict) and set(md) == set(SLOTS), f"{w}.moddy", "want release, prerelease and unknown")
            for kind in SLOTS:
                if md[kind] is not None:
                    _check_github_pin(md[kind], f"{w}.moddy.{kind}", repos["moddy"])
                    _check_mod_jar(md[kind], f"{w}.moddy.{kind}", "moddingfromamod")
        wd = v.get("worlds")
        if wd is not None:
            _need(isinstance(wd, dict) and set(wd) <= set(invite.WORLDS), f"{w}.worlds", "unknown world")
            for name, e in wd.items():
                _need(isinstance(e, dict) and set(e) == set(SLOTS), f"{w}.worlds.{name}", "bad entry")
                for kind in SLOTS:
                    if e[kind] is not None:
                        _check_github_pin(e[kind], f"{w}.worlds.{name}.{kind}", repos["worlds"])
                        _check_mod_jar(e[kind], f"{w}.worlds.{name}.{kind}", "moddy" + name)
    if "interim" in b:
        _need(isinstance(b["interim"], str) and INTERIM.fullmatch(b["interim"]), "interim",
              "the reason is not a short plain sentence")
    un = b.get("unsupported")
    if un is not None:
        _need(isinstance(un, dict), "unsupported", "not an object")
        for mc, why in un.items():
            _need(re.fullmatch(r"[0-9]+(\.[0-9]+)+", mc) and mc not in vs, f"unsupported.{mc}",
                  "not a Minecraft version, or one the bundle supports")
            _need(isinstance(why, str) and re.fullmatch(r"[A-Za-z0-9 .,;:()'+-]{3,120}", why), f"unsupported.{mc}",
                  "the reason is not a short plain sentence")
    bo = b.get("beta_only")
    if bo is not None:
        _need(isinstance(bo, list), "beta_only", "not a list")
        for mc in bo:
            _need(isinstance(mc, str) and re.fullmatch(r"[0-9]+(\.[0-9]+)+", mc), "beta_only", f"{mc!r} is not a Minecraft version")
            _need(mc not in vs and mc not in (b.get("solo") or {}), "beta_only",
                  f"{mc} is offered (versions or solo), and a beta-only version never is")
        _need(bo == invite.sorted_mc(set(bo)), "beta_only", "not sorted oldest first, or a version twice")
    if "solo" in b:
        _check_solo(b)
    if "summary" in b:
        _need(b["summary"] == summarize(b), "summary", "does not match the bundle (regenerate it with summarize())")
    return b


SOLO_KEYS = {"neoforge", "neoforge_from", "moddy"}


def _check_solo(b):
    so, vs = b["solo"], b["versions"]
    _need(isinstance(so, dict), "solo", "not an object")
    for mc, e in so.items():
        w = f"solo.{mc}"
        _need(re.fullmatch(r"[0-9]+(\.[0-9]+)+", mc) and isinstance(e, dict) and set(e) == SOLO_KEYS, w,
              "want neoforge, neoforge_from and moddy")
        _need(isinstance(e["neoforge"], str) and re.fullmatch(r"[0-9]+(\.[0-9]+){2,3}(-beta)?", e["neoforge"]), w,
              "no NeoForge version")
        _need(isinstance(e["neoforge_from"], str) and e["neoforge_from"], w, "no neoforge_from")
        _need(e["moddy"] is not None, w, "no Moddy release (Just Moddy needs one)")
        _check_github_pin(e["moddy"], f"{w}.moddy", b["repositories"]["moddy"])
        _need(e["moddy"]["asset"] == f"moddingfromamod-{e['moddy']['version']}+mc{mc}.jar", f"{w}.moddy",
              f"asset is not Moddy's jar for Minecraft {mc}")
        if mc in vs:
            _need(e["neoforge"] == vs[mc]["neoforge"], w, f"NeoForge is not versions.{mc}'s")
            _need(e["moddy"] == ((vs[mc].get("moddy") or {}).get("release")), w,
                  f"moddy is not versions.{mc}.moddy.release")
    for mc, v in vs.items():
        if (v.get("moddy") or {}).get("release"):
            _need(mc in so, "solo", f"no entry for {mc}, which pins a full Moddy release")


def solo_versions(b):
    """{mc: {"neoforge", "neoforge_from", "moddy": PIN}} for every Minecraft version Just Moddy is offered on, oldest
    first: the bundle's `solo`, or for a bundle without one, the versions of `versions` with a full Moddy release."""
    so = b.get("solo")
    if so is None:
        vs = b["versions"]
        so = {mc: {"neoforge": v["neoforge"], "neoforge_from": v.get("neoforge_from") or "", "moddy": v["moddy"]["release"]}
              for mc, v in vs.items() if (v.get("moddy") or {}).get("release")}
    return {mc: so[mc] for mc in invite.sorted_mc(so)}


def solo_supports(b, mc):
    return mc in solo_versions(b)


def friends_supports(b, mc):
    return mc in b["versions"]


def solo_order(b):
    """Just Moddy's versions in the order its pickers list them: the ones that also have Play with friends (a family can
    add friends there later), newest first, then the Just-Moddy-only ones, newest first."""
    so = list(reversed(list(solo_versions(b))))
    return [mc for mc in so if friends_supports(b, mc)] + [mc for mc in so if not friends_supports(b, mc)]


def solo_default(b):
    """The version Just Moddy offers first: the newest that also supports Play with friends, else the newest."""
    return (solo_order(b) or [None])[0]


def beta_only(b):
    """The Minecraft versions NeoForge only ever had a beta for (F24): never offered, and a game on one is shown greyed
    with beta_only_line(). An older bundle has no `beta_only` (none)."""
    return list(b.get("beta_only") or [])


def newer_schema_line(schema):
    """A bundle written for a newer installer (F27): the player downloads the newest one (the Java installer has the
    same words)."""
    return (f"this needs a newer installer (bundle schema {schema}, this installer reads {SCHEMA}): download the "
            f"newest Moddy Friends installer from {INSTALLER_PAGE} and run it again")


def offline_line(what, e):
    """The words for a bundle that could not be downloaded: the installer needs the internet (F27)."""
    return f"Moddy Friends needs the internet: {what} could not be downloaded from GitHub ({e}). Check the connection and try again."


def current(net):
    """The bundle to install from now (F27): current.json on the rolling `bundles` release. No fallback."""
    try:
        raw = net.get(CURRENT_URL)
    except OSError as e:
        raise BadBundle(offline_line(f"the list of what to install ({CURRENT_URL})", e))
    return parse(raw.decode("utf-8"))


def beta_only_line(mc):
    """The one line a player sees for a game on a beta-only version (the Java installer has the same words)."""
    return f"Minecraft {mc} only ever had a test version of NeoForge, so Moddy can't be added to it."


def summarize(b):
    """The website's (and the README's) view of a bundle: the supported versions on one line, the unsupported ones
    grouped by reason, and the supported versions with no full Moddy release (the installer installs no Moddy there).
    A beta-only version is left out altogether (F24: it is not put in front of anyone)."""
    vs = b["versions"]
    groups = {}
    beta = set(beta_only(b))
    for mc in [m for m in invite.sorted_mc(b.get("unsupported") or {}) if m not in beta]:
        groups.setdefault(b["unsupported"][mc], []).append(mc)
    return {"supported": ", ".join(invite.sorted_mc(vs)),
            "unsupported": groups,
            "without_moddy": [mc for mc in invite.sorted_mc(vs) if not (vs[mc].get("moddy") or {}).get("release")]}


def summary_markdown(b):
    """The README's "Supported versions" section body for bundle `b` (tests/test_bundle.py keeps the README in step
    with the newest bundle)."""
    sm = b.get("summary") or summarize(b)
    out = [f"From bundle `{b['id']}`:", "",
           f"- **Play with friends:** {sm['supported']}."]
    for why, mcs in sorted(sm["unsupported"].items(), key=lambda kv: invite.mc_key(kv[1][0])):
        out.append(f"- **Not with friends, {why}:** {', '.join(mcs)}.")
    if sm["without_moddy"]:
        out.append(f"- **Supported without Moddy** (Moddy has no full release there yet): {', '.join(sm['without_moddy'])}.")
    so = list(solo_versions(b))
    only = [mc for mc in so if not friends_supports(b, mc)]
    out.append(f"- **Just Moddy** (NeoForge and Moddy, no multiplayer mods): {', '.join(so) or 'none'}"
               + (f"; of these, Just Moddy only: {', '.join(only)}." if only else "."))
    return "\n".join(out) + "\n"


def dumps(b):
    """The one serialisation: sorted keys, two-space indent, a final newline (the same inputs give the same bytes)."""
    return json.dumps(b, indent=2, sort_keys=True, ensure_ascii=True) + "\n"


def parse(text, want_id=None):
    try:
        b = json.loads(text)
    except ValueError:
        raise BadBundle("bundle: not JSON")
    validate(b)
    if want_id and b["id"] != want_id:
        raise BadBundle(f"bundle: asked for {want_id}, the file is {b['id']}")
    return b


def local_ids(folder=None):
    d = pathlib.Path(folder or LOCAL_DIR)
    ids = [p.stem for p in d.glob("*.json") if invite.BUNDLE_RE.fullmatch(p.stem)] if d.is_dir() else []
    return sorted(ids, key=id_key)


def id_key(i):
    date, n = i.split(".")
    return (date, int(n))


def newest_local(folder=None):
    ids = local_ids(folder)
    if not ids:
        raise BadBundle(f"no bundle in {folder or LOCAL_DIR}")
    return load_local(ids[-1], folder)


def load_local(bid, folder=None):
    p = pathlib.Path(folder or LOCAL_DIR) / f"{bid}.json"
    if not p.is_file():
        return None
    return parse(p.read_text(encoding="utf-8"), bid)


def fetch(bid, net, folder=None, local=True):
    """Bundle `bid` from the local bundles/ folder (unless `local` is false), else bundle-<bid>.json on the rolling
    `bundles` release (a plain download, F27), else that asset on any of this repository's releases (the API)."""
    if not invite.BUNDLE_RE.fullmatch(bid or ""):
        raise BadBundle(f"{bid!r} is not a bundle id")
    if local:
        b = load_local(bid, folder)
        if b is not None:
            return b
    name = f"bundle-{bid}.json"
    try:
        direct = net.get(DOWNLOADS + name)
    except OSError:
        direct = None                    # not on the rolling release (or no answer): ask the release list
    if direct is not None:
        return parse(direct.decode("utf-8"), bid)
    try:
        rels = net.github_releases(FRIENDS_REPO)
    except OSError as e:
        raise BadBundle(offline_line(f"bundle {bid} ({name})", e))
    for r in rels:
        if r.get("draft"):
            continue
        for a in r.get("assets", []):
            url = a.get("browser_download_url", "")
            if a.get("name") == name and url.startswith(f"https://github.com/{FRIENDS_REPO}/releases/download/"):
                try:
                    return parse(net.get(url).decode("utf-8"), bid)
                except OSError as e:
                    raise BadBundle(f"bundle {bid}: download failed ({e})")
    raise BadBundle(f"bundle {bid} is not published (no {name} in {FRIENDS_REPO}'s releases): "
                    "the host may need a newer installer, or the invitation is wrong")


def enabled_mods(b):
    return [k for k in sorted(b["mods"]) if b["mods"][k].get("enabled", True)]
