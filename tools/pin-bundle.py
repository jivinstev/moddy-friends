#!/usr/bin/env python3
"""Pin the multiplayer bundle: one file covering every Minecraft version the multiplayer mods support (F9).

    python3 tools/pin-bundle.py [--out-dir bundles] [--date YYYY-MM-DD] [--no-worlds] [--force] [--print]

For each Minecraft release version from 1.21.1 up (Modrinth's own game-version list, never a fixed one):
  * Essential (Modrinth `essential`) and Simple Voice Chat (`simple-voice-chat`): the newest NeoForge build for that
    version, a release when there is one, else a beta (the channel is recorded). A version without both is left out.
  * Moddy (jivinstev/ModdyTheWishWatch): the newest FULL release tagged moddingfromamod-<ver>-mc<mc>, and the newest
    pre-release, each with its jar's sha256 (GitHub's asset digest, else the release's SHA256SUMS); `null` when Moddy
    has no release for that version.
  * Moddy Worlds (jivinstev/Moddy-Worlds, isle-<ver>-mc<mc> and arena-<ver>-mc<mc>) the same way, with the Moddy
    version each one's core.lock pins (`requires_core`). --no-worlds records `worlds: null` (not pinned).
  * NeoForge: the version Moddy's full release was built on (neo_version in its gradle.properties at the tag), else
    the newest NeoForge release of that line on maven.neoforged.net (a beta only when the line has no release).
  * AutoModpack: a disabled slot, not pinned (F3: not in V1).

Writes bundles/<date>.<n>.json, n the next free number for the date -- unless the newest bundle already says the
same (then nothing is written; --force writes anyway). The same inputs give the same bytes (sorted keys, no
timestamps). Hosts contacted: api.modrinth.com, maven.neoforged.net, api.github.com and github.com. GITHUB_TOKEN, when
set, is sent to api.github.com only. Exit 0 written or unchanged; 1 failed; 2 usage.
"""
import argparse, base64, datetime, hashlib, json, pathlib, re, sys, urllib.error, urllib.parse, urllib.request
import os

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from moddy_friends import bundle as B  # noqa: E402

MODRINTH = "https://api.modrinth.com/v2"
NEO_META = "https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml"
# current_only: only Minecraft versions the mod's newest version still has a build for. Essential is a live network
# service (friends, invites, the relay): a Minecraft version it stopped building for is not offered, even where an old
# build exists (on 2026-12-02 that drops 1.21.3, 1.21.5 and 1.21.7, whose newest Essential is 1.4.1.1, not 1.5.2).
MODS = {"essential": {"name": "Essential", "modrinth": "essential", "current_only": True},
        "voicechat": {"name": "Simple Voice Chat", "modrinth": "simple-voice-chat"},
        "automodpack": {"name": "AutoModpack", "modrinth": "automodpack", "enabled": False,
                        "why": "F3: not in V1; added (labelled beta) once the spike proves it works through Essential's relay"}}
MODDY_REPO, WORLDS_REPO = B.TRUSTED_REPOS
TAG = re.compile(r"^(?P<series>[a-z]+)-(?P<ver>[0-9]+\.[0-9]+\.[0-9]+)-mc(?P<mc>[0-9]+(?:\.[0-9]+)+)$")
FLOOR = (1, 21, 1)


class Fail(Exception):
    pass


def vkey(v):
    return tuple(int(x) for x in re.findall(r"[0-9]+", v))


def http_get(url):
    h = {"User-Agent": "moddy-friends-pin-bundle"}
    if url.startswith("https://api.github.com/"):
        h["Accept"] = "application/vnd.github+json"
        if os.environ.get("GITHUB_TOKEN"):
            h["Authorization"] = "Bearer " + os.environ["GITHUB_TOKEN"]
    with urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=120) as r:
        return r.read()


def jget(get, url):
    return json.loads(get(url).decode("utf-8"))


# ── Modrinth ───────────────────────────────────────────────────────────────────────────────────────────────────────
def game_versions(get):
    """Minecraft release versions >= 1.21.1, oldest first, from Modrinth's game-version tags."""
    tags = jget(get, f"{MODRINTH}/tag/game_version")
    vs = {t["version"] for t in tags if t.get("version_type") == "release" and re.fullmatch(r"[0-9]+(\.[0-9]+)+", t["version"])}
    return sorted((v for v in vs if vkey(v) >= FLOOR), key=vkey)


def modrinth_current(get, slug):
    """The version_number of `slug`'s newest NeoForge release (by publication date)."""
    q = urllib.parse.urlencode({"loaders": json.dumps(["neoforge"])})
    vs = [v for v in jget(get, f"{MODRINTH}/project/{slug}/version?{q}") if v.get("version_type") == "release"]
    vs.sort(key=lambda v: (v.get("date_published", ""), v["id"]), reverse=True)
    return vs[0]["version_number"] if vs else None


def modrinth_pin(get, slug, mc, current=None):
    """The newest NeoForge build of `slug` for `mc`: a release, else a beta; None when there is neither, or when
    `current` is given and that build is not of version `current`."""
    q = urllib.parse.urlencode({"loaders": json.dumps(["neoforge"]), "game_versions": json.dumps([mc])})
    vs = [v for v in jget(get, f"{MODRINTH}/project/{slug}/version?{q}")
          if mc in v.get("game_versions", []) and "neoforge" in v.get("loaders", [])]
    vs.sort(key=lambda v: (v.get("date_published", ""), v["id"]), reverse=True)
    for channel in ("release", "beta"):
        for v in vs:
            if v.get("version_type") != channel:
                continue
            files = [f for f in v.get("files", []) if f.get("filename", "").endswith(".jar")]
            f = next((f for f in files if f.get("primary")), files[0] if files else None)
            if not f:
                continue
            pin = {"channel": channel, "version_id": v["id"], "version_number": v["version_number"],
                   "filename": f["filename"], "size": f["size"], "sha512": f["hashes"]["sha512"], "url": f["url"]}
            if not B.MODRINTH_URL.fullmatch(pin["url"]):
                raise Fail(f"{slug} {v['id']}: file url {pin['url']} is not on cdn.modrinth.com")
            return pin if current is None or pin["version_number"] == current else None
    return None


# ── NeoForge ───────────────────────────────────────────────────────────────────────────────────────────────────────
def neo_line(mc):
    p = mc.split(".")
    return ".".join(p[1:3]) if p[0] == "1" else ".".join((p + ["0"])[:3])


def neo_newest(versions, mc):
    line = neo_line(mc) + "."
    mine = [v for v in versions if v.startswith(line) and re.fullmatch(r"[0-9.]+(-beta)?", v)
            and v[len(line):].split("-")[0].isdigit()]
    rel = [v for v in mine if not v.endswith("-beta")]
    pool = rel or mine
    return max(pool, key=vkey) if pool else None


# ── GitHub ─────────────────────────────────────────────────────────────────────────────────────────────────────────
def releases(get, repo):
    out, page = [], 1
    while True:
        got = jget(get, f"https://api.github.com/repos/{repo}/releases?per_page=100&page={page}")
        out += got
        if len(got) < 100:
            return out
        page += 1


def file_at(get, repo, ref, path):
    try:
        d = jget(get, f"https://api.github.com/repos/{repo}/contents/{path}?ref={urllib.parse.quote(ref)}")
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise
    return base64.b64decode(d.get("content", "")).decode("utf-8", "replace")


def props(text):
    out = {}
    for line in (text or "").splitlines():
        m = re.match(r"\s*([\w.]+)\s*=\s*(.*?)\s*$", line)
        if m and not line.lstrip().startswith("#"):
            out[m.group(1)] = m.group(2)
    return out


def asset_pin(get, repo, rel, want):
    a = next((a for a in rel.get("assets", []) if a.get("name") == want), None)
    if not a:
        raise Fail(f"{repo} {rel['tag_name']}: no asset {want}")
    d = a.get("digest") or ""
    sha = d.split(":", 1)[1] if d.startswith("sha256:") else None
    if not sha:
        sums = next((x for x in rel.get("assets", []) if x["name"] in ("SHA256SUMS", "SHA256SUMS.txt")), None)
        for line in (get(sums["browser_download_url"]).decode("utf-8", "replace").splitlines() if sums else []):
            p = line.split()
            if len(p) == 2 and p[1].lstrip("*") == want:
                sha = p[0].lower()
    if not sha:
        raise Fail(f"{repo} {rel['tag_name']} {want}: no sha256 (no GitHub digest, no SHA256SUMS)")
    return {"tag": rel["tag_name"], "asset": want, "url": a["browser_download_url"], "sha256": sha.lower(),
            "size": a["size"]}


def series(rels, name, asset_fmt):
    """{mc: {"release": (version, rel) | None, "prerelease": (version, rel) | None}} for one tag series."""
    out = {}
    for r in rels:
        m = TAG.match(r.get("tag_name", ""))
        if not m or r.get("draft") or m["series"] != name:
            continue
        e = out.setdefault(m["mc"], {"release": None, "prerelease": None})
        kind = "prerelease" if r.get("prerelease") else "release"
        if e[kind] is None or vkey(m["ver"]) > vkey(e[kind][0]):
            e[kind] = (m["ver"], r)
    return out


def pins_for(get, repo, s, mc, asset_fmt, extra=None):
    e = s.get(mc)
    if not e:
        return None
    out = {}
    for kind in ("release", "prerelease"):
        if e[kind] is None:
            out[kind] = None
            continue
        ver, rel = e[kind]
        p = {"version": ver, **asset_pin(get, repo, rel, asset_fmt.format(ver=ver, mc=mc))}
        if extra:
            p.update(extra(rel))
        out[kind] = p
    return out


def core_of(get, world):
    def f(rel):
        t = props(file_at(get, WORLDS_REPO, rel["tag_name"], f"{world}/core.lock"))
        m = TAG.match(t.get("core_tag", ""))
        return {"requires_core": m["ver"] if m else None}
    return f


# ── the bundle ─────────────────────────────────────────────────────────────────────────────────────────────────────
def build(get, bid, worlds=True, log=print):
    mcs = game_versions(get)
    neos = re.findall(r"<version>([^<]+)</version>", get(NEO_META).decode("utf-8", "replace"))
    try:
        moddy = series(releases(get, MODDY_REPO), "moddingfromamod", None)
    except (OSError, ValueError) as e:
        raise Fail(f"{MODDY_REPO}: releases could not be read ({e})")
    wrels = None
    if worlds:
        try:
            wrels = releases(get, WORLDS_REPO)
        except (OSError, ValueError) as e:
            raise Fail(f"{WORLDS_REPO}: releases could not be read ({e}); --no-worlds pins without Moddy Worlds")
    current = {k: modrinth_current(get, m["modrinth"]) for k, m in MODS.items() if m.get("current_only")}
    versions = {}
    for mc in mcs:
        mods = {}
        for k, m in MODS.items():
            if m.get("enabled", True):
                mods[k] = modrinth_pin(get, m["modrinth"], mc, current.get(k))
        missing = [k for k, p in mods.items() if p is None]
        if missing:
            log(f"  {mc}: left out (no NeoForge build of " + ", ".join(
                MODS[k]["name"] + (f" {current[k]}" if k in current else "") for k in missing) + ")")
            continue
        md = pins_for(get, MODDY_REPO, moddy, mc, "moddingfromamod-{ver}+mc{mc}.jar")
        neo, src = None, None
        if md and md["release"]:
            neo = props(file_at(get, MODDY_REPO, md["release"]["tag"], "gradle.properties")).get("neo_version")
            src = f"Moddy {md['release']['tag']}" if neo else None
        if not neo:
            neo, src = neo_newest(neos, mc), "maven.neoforged.net (newest of the line)"
        if not neo:
            log(f"  {mc}: left out (no NeoForge for it on maven.neoforged.net)")
            continue
        wd = None
        if worlds:
            wd = {}
            for w in ("isle", "arena"):
                p = pins_for(get, WORLDS_REPO, series(wrels, w, None), mc, w + "-{ver}+mc{mc}.jar", core_of(get, w))
                wd[w] = p or {"release": None, "prerelease": None}
        versions[mc] = {"neoforge": neo, "neoforge_from": src, "mods": mods, "moddy": md, "worlds": wd}
        log(f"  {mc}: NeoForge {neo}; " + "; ".join(f"{MODS[k]['name']} {p['version_number']} ({p['channel']})"
                                                     for k, p in sorted(mods.items()))
            + f"; Moddy {md['release']['version'] if md and md['release'] else 'none'}")
    b = {"schema": B.SCHEMA, "id": bid, "repositories": {"moddy": MODDY_REPO, "worlds": WORLDS_REPO},
         "mods": MODS, "versions": versions}
    return B.validate(json.loads(json.dumps(b)))


def next_id(out_dir, date):
    ns = [int(i.split(".")[1]) for i in B.local_ids(out_dir) if i.startswith(date + ".")]
    return f"{date}.{max(ns) + 1 if ns else 1}"


def same(a, b):
    return {**a, "id": ""} == {**b, "id": ""}


def main(argv=None, get=http_get, log=print):
    ap = argparse.ArgumentParser(description="Pin the multiplayer bundle.")
    ap.add_argument("--out-dir", default=str(ROOT / "bundles"))
    ap.add_argument("--date", default=datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d"))
    ap.add_argument("--no-worlds", action="store_true", help="do not pin Moddy Worlds (worlds: null)")
    ap.add_argument("--force", action="store_true", help="write even when the newest bundle says the same")
    ap.add_argument("--print", action="store_true", help="print the bundle, write nothing")
    a = ap.parse_args(argv)
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", a.date):
        ap.error("--date is YYYY-MM-DD")
    out = pathlib.Path(a.out_dir)
    bid = next_id(out, a.date)
    try:
        b = build(get, bid, not a.no_worlds, log)
    except (Fail, B.BadBundle, urllib.error.URLError, OSError, ValueError, KeyError) as e:
        log(f"pin-bundle: {e}")
        return 1
    text = B.dumps(b)
    if a.print:
        sys.stdout.write(text)
        return 0
    ids = B.local_ids(out)
    if ids and not a.force:
        cur = B.load_local(ids[-1], out)
        if cur and same(cur, b):
            log(f"pin-bundle: unchanged since {ids[-1]}; nothing written")
            return 0
    out.mkdir(parents=True, exist_ok=True)
    p = out / f"{bid}.json"
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    log(f"pin-bundle: wrote {p} ({len(b['versions'])} Minecraft versions: {', '.join(b['versions'])}; "
        f"sha256 {hashlib.sha256(text.encode('utf-8')).hexdigest()[:16]})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
