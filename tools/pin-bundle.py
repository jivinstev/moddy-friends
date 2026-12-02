#!/usr/bin/env python3
"""Pin the multiplayer bundle: one file covering every Minecraft version the multiplayer mods support (F9).

    python3 tools/pin-bundle.py [--out-dir bundles] [--date YYYY-MM-DD] [--no-worlds] [--force] [--print]

For each Minecraft release version from 1.21.1 up (Modrinth's own game-version list, never a fixed one):
  * Essential (Modrinth `essential`) and Simple Voice Chat (`simple-voice-chat`): the newest NeoForge build for that
    version, a release when there is one, else a beta (the channel is recorded). A version without both is left out.
  * Moddy (jivinstev/ModdyTheWishWatch): the newest FULL release tagged moddingfromamod-<ver>-mc<mc>, and the newest
    pre-release, each with its jar's sha256 and where that came from (`sha256_source`: GitHub's asset digest, the
    release's SHA256SUMS, or computed here from the downloaded jar); `null` when Moddy has no release for the version.
  * Moddy Worlds (jivinstev/Moddy-Worlds, isle-<ver>-mc<mc> and arena-<ver>-mc<mc>, jars moddy<world>-<ver>+mc<mc>.jar)
    the same way, with the Moddy version each one's core.lock pins (`requires_core`). --no-worlds records
    `worlds: null` (not pinned).
  * Without GitHub's REST API (refused, rate limited) nothing stops: tags come from `git ls-remote`, files at a tag from
    a shallow git fetch, whether a release is full or a pre-release from its release page, and the jar is downloaded
    from its release URL and hashed here. When the release page cannot be read either, the flag is not guessed: the
    newest tag whose jar downloads is recorded under `unknown` (next to `release` and `prerelease`).
  * NeoForge: the version Moddy's full release was built on (neo_version in its gradle.properties at the tag), else
    the newest NeoForge release of that line on maven.neoforged.net (a beta only when the line has no release).
  * Every candidate version left out is recorded with its reason (`unsupported`: "no Essential build for NeoForge",
    "only an older Essential version (1.4.1.1)", ...), and `summary` says the same for the website (bundle.summarize()).
  * AutoModpack: a disabled slot, not pinned (F3: not in V1).

Writes bundles/<date>.<n>.json, n the next free number for the date -- unless the newest bundle already says the
same (then nothing is written; --force writes anyway). The same inputs give the same bytes (sorted keys, no
timestamps). Hosts contacted: api.modrinth.com, maven.neoforged.net, api.github.com and github.com (git too).
GITHUB_TOKEN, when set, is sent to api.github.com only. Exit 0 written or unchanged; 1 failed; 2 usage.
"""
import argparse, base64, datetime, hashlib, json, pathlib, re, sys, urllib.error, urllib.parse, urllib.request
import os, subprocess, tempfile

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


def modrinth_pin(get, slug, mc):
    """The newest NeoForge build of `slug` for `mc`: a release, else a beta; None when there is neither."""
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
            return pin
    return None


def why_left_out(pins, current):
    """The reason a Minecraft version is not supported, from its pins ({key: pin or None}) and the current-only mods'
    newest versions: "no Essential build for NeoForge", "only an older Essential version (1.4.1.1)", joined by "; "."""
    out = []
    for k, p in sorted(pins.items(), key=lambda kv: list(MODS).index(kv[0])):
        name = MODS[k]["name"]
        if p is None:
            out.append(f"no {name} build for NeoForge")
        elif k in current and p["version_number"] != current[k]:
            out.append(f"only an older {name} version ({p['version_number']})")
    return "; ".join(out)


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
def run_git(args, cwd=None):
    r = subprocess.run(["git"] + args, cwd=cwd, capture_output=True, timeout=600,
                       env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
    if r.returncode:
        raise OSError(f"git {args[0]}: {r.stderr.decode('utf-8', 'replace').strip()[-200:]}")
    return r.stdout


class GitHub:
    """GitHub reads. The REST API when it answers (release list, pre-release flag, asset digest, files at a tag); when
    it does not, nothing needs it: tags come from `git ls-remote`, files at a tag from a shallow blob-less git fetch,
    the full/pre-release flag from the release page (else it is recorded as unknown, never guessed), and the asset is
    downloaded from its release URL and hashed here (`sha256_source: computed`)."""

    def __init__(self, get, git=run_git, log=print):
        self.get, self.git, self.log = get, git, log
        self._rels, self._tags, self._dirs = {}, {}, {}

    def releases(self, repo):
        """The API's release list, or None when the API cannot be read."""
        if repo not in self._rels:
            out, page = [], 1
            try:
                while True:
                    got = jget(self.get, f"https://api.github.com/repos/{repo}/releases?per_page=100&page={page}")
                    out += got
                    if len(got) < 100:
                        break
                    page += 1
                self._rels[repo] = out
            except (OSError, ValueError) as e:
                self.log(f"  {repo}: GitHub's API did not answer ({e}); reading tags with git and assets by download")
                self._rels[repo] = None
        return self._rels[repo]

    def tags(self, repo):
        if repo not in self._tags:
            out = self.git(["ls-remote", "--tags", "--refs", f"https://github.com/{repo}.git"]).decode("utf-8", "replace")
            self._tags[repo] = [l.split("refs/tags/", 1)[1] for l in out.splitlines() if "refs/tags/" in l]
        return self._tags[repo]

    def file_at(self, repo, tag, path):
        try:
            d = jget(self.get, f"https://api.github.com/repos/{repo}/contents/{path}?ref={urllib.parse.quote(tag)}")
            return base64.b64decode(d.get("content", "")).decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
        except (OSError, ValueError):
            pass
        if repo not in self._dirs:
            self._dirs[repo] = tempfile.mkdtemp(prefix="pin-bundle-git-")
            self.git(["init", "-q", "--bare", self._dirs[repo]])
        d = self._dirs[repo]
        self.git(["fetch", "-q", "--depth", "1", "--filter=blob:none", f"https://github.com/{repo}.git",
                  f"refs/tags/{tag}:refs/tags/{tag}"], cwd=d)
        try:
            return self.git(["show", f"refs/tags/{tag}:{path}"], cwd=d).decode("utf-8", "replace")
        except OSError:
            return None

    def page_status(self, repo, tag):
        """'full', 'pre', 'none' (a tag with no release) or None (the page could not be read: unknown)."""
        try:
            html = self.get(f"https://github.com/{repo}/releases/tag/{urllib.parse.quote(tag)}").decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            return "none" if e.code == 404 else None
        except OSError:
            return None
        return "pre" if re.search(r">\s*Pre-release\s*<", html) else "full"

    def download(self, url):
        try:
            return self.get(url)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            raise


def props(text):
    out = {}
    for line in (text or "").splitlines():
        m = re.match(r"\s*([\w.]+)\s*=\s*(.*?)\s*$", line)
        if m and not line.lstrip().startswith("#"):
            out[m.group(1)] = m.group(2)
    return out


def asset_pin(gh, repo, rel, want):
    a = next((a for a in rel.get("assets", []) if a.get("name") == want), None)
    if not a:
        raise Fail(f"{repo} {rel['tag_name']}: no asset {want}")
    d = a.get("digest") or ""
    sha, src = (d.split(":", 1)[1], "github-digest") if d.startswith("sha256:") else (None, None)
    if not sha:
        sums = next((x for x in rel.get("assets", []) if x["name"] in ("SHA256SUMS", "SHA256SUMS.txt")), None)
        for line in (gh.get(sums["browser_download_url"]).decode("utf-8", "replace").splitlines() if sums else []):
            p = line.split()
            if len(p) == 2 and p[1].lstrip("*") == want:
                sha, src = p[0].lower(), "sha256sums"
    if not sha:
        data = gh.download(a["browser_download_url"])
        if data is None:
            raise Fail(f"{repo} {rel['tag_name']} {want}: no sha256 and the asset cannot be downloaded")
        sha, src = hashlib.sha256(data).hexdigest(), "computed"
    return {"tag": rel["tag_name"], "asset": want, "url": a["browser_download_url"], "sha256": sha.lower(),
            "size": a["size"], "sha256_source": src}


def empty_entry():
    return {"release": None, "prerelease": None, "unknown": None}


def pins_for(gh, repo, name, mc, asset_fmt, extra=None):
    """{"release", "prerelease", "unknown"} for series `name` on Minecraft `mc`, or None when it has no tag for it.
    With the API: the newest full release and the newest pre-release (`unknown` null). Without: the newest tag whose
    asset downloads, filed by its release page's flag, or as `unknown` when that page cannot be read."""
    rels = gh.releases(repo)
    e = empty_entry()
    if rels is not None:
        best = {}
        for r in rels:
            m = TAG.match(r.get("tag_name", ""))
            if not m or r.get("draft") or m["series"] != name or m["mc"] != mc:
                continue
            kind = "prerelease" if r.get("prerelease") else "release"
            if kind not in best or vkey(m["ver"]) > vkey(best[kind][0]):
                best[kind] = (m["ver"], r)
        if not best:
            return None
        for kind, (ver, rel) in best.items():
            e[kind] = {"version": ver, **asset_pin(gh, repo, rel, asset_fmt.format(ver=ver, mc=mc))}
            if extra:
                e[kind].update(extra(rel["tag_name"]))
        return e
    found = sorted((m["ver"] for m in (TAG.match(t) for t in gh.tags(repo)) if m and m["series"] == name and m["mc"] == mc),
                   key=vkey, reverse=True)
    if not found:
        return None
    for ver in found:
        tag = f"{name}-{ver}-mc{mc}"
        status = gh.page_status(repo, tag)
        if status == "none":
            continue
        slot = {"full": "release", "pre": "prerelease", None: "unknown"}[status]
        if e[slot] is not None:
            continue
        asset = asset_fmt.format(ver=ver, mc=mc)
        url = f"https://github.com/{repo}/releases/download/{tag}/{urllib.parse.quote(asset)}"
        data = gh.download(url)
        if data is None:
            continue
        e[slot] = {"version": ver, "tag": tag, "asset": asset, "url": url, "sha256": hashlib.sha256(data).hexdigest(),
                   "size": len(data), "sha256_source": "computed"}
        if extra:
            e[slot].update(extra(tag))
        if slot in ("release", "unknown"):
            break
    return e if any(e.values()) else None


def core_of(gh, world):
    def f(tag):
        t = props(gh.file_at(WORLDS_REPO, tag, f"{world}/core.lock"))
        m = TAG.match(t.get("core_tag", ""))
        return {"requires_core": m["ver"] if m else None}
    return f


# ── the bundle ─────────────────────────────────────────────────────────────────────────────────────────────────────
def build(get, bid, worlds=True, log=print, git=run_git):
    gh = GitHub(get, git, log)
    mcs = game_versions(get)
    neos = re.findall(r"<version>([^<]+)</version>", get(NEO_META).decode("utf-8", "replace"))
    current = {k: modrinth_current(get, m["modrinth"]) for k, m in MODS.items() if m.get("current_only")}
    versions, unsupported = {}, {}
    for mc in mcs:
        mods = {}
        for k, m in MODS.items():
            if m.get("enabled", True):
                mods[k] = modrinth_pin(get, m["modrinth"], mc)
        why = why_left_out(mods, current)
        if why:
            log(f"  {mc}: left out ({why})")
            unsupported[mc] = why
            continue
        md = pins_for(gh, MODDY_REPO, "moddingfromamod", mc, "moddingfromamod-{ver}+mc{mc}.jar")
        neo, src = None, None
        built = md and (md["release"] or md["unknown"])
        if built:
            neo = props(gh.file_at(MODDY_REPO, built["tag"], "gradle.properties")).get("neo_version")
            src = f"Moddy {built['tag']}" if neo else None
        if not neo:
            neo, src = neo_newest(neos, mc), "maven.neoforged.net (newest of the line)"
        if not neo:
            log(f"  {mc}: left out (no NeoForge for it on maven.neoforged.net)")
            unsupported[mc] = "no NeoForge release on maven.neoforged.net"
            continue
        wd = None
        if worlds:
            wd = {}
            for w in ("isle", "arena"):
                p = pins_for(gh, WORLDS_REPO, w, mc, "moddy" + w + "-{ver}+mc{mc}.jar", core_of(gh, w))
                wd[w] = p or empty_entry()
        versions[mc] = {"neoforge": neo, "neoforge_from": src, "mods": mods, "moddy": md, "worlds": wd}
        log(f"  {mc}: NeoForge {neo}; " + "; ".join(f"{MODS[k]['name']} {p['version_number']} ({p['channel']})"
                                                     for k, p in sorted(mods.items()))
            + f"; Moddy {pin_word(md)}" + ("; Worlds " + ", ".join(f"{w} {pin_word(e)}" for w, e in wd.items()) if wd else ""))
    b = {"schema": B.SCHEMA, "id": bid, "repositories": {"moddy": MODDY_REPO, "worlds": WORLDS_REPO},
         "mods": MODS, "versions": versions, "unsupported": unsupported}
    b["summary"] = B.summarize(b)
    return B.validate(json.loads(json.dumps(b)))


def pin_word(e):
    if not e:
        return "none"
    for slot, word in (("release", ""), ("unknown", " (full/pre-release unknown)"), ("prerelease", " (pre-release only)")):
        if e.get(slot):
            return e[slot]["version"] + word
    return "none"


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
