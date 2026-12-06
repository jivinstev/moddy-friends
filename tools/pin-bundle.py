#!/usr/bin/env python3
"""Pin the multiplayer bundle: one file covering every Minecraft version the multiplayer mods support (F9).

    python3 tools/pin-bundle.py [--out-dir bundles] [--date YYYY-MM-DD] [--no-worlds] [--interim] [--hold KEY=VERSION ...]
                                [--take moddy|isle|arena=X.Y.Z ...] [--friends-from ID] [--follow ID] [--force] [--print]

For each Minecraft release version from 1.21.1 up (Modrinth's own game-version list, never a fixed one):
  * e4all (Modrinth `e4all`, F13) and Simple Voice Chat (`simple-voice-chat`): the newest NeoForge build for that
    version, a release when there is one, else a beta (the channel is recorded); e4all's Android builds are skipped.
    AutoModpack (`automodpack`, F17): its pinned version (`version`, with the reason in `why`), the one tested through
    e4all. A version without all three is left out.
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
    the newest NeoForge release of that line on maven.neoforged.net. A version whose line has only betas there is
    never offered (F24): it is listed in `beta_only`, and in `unsupported` with BETA_WHY.
  * Every candidate version left out is recorded with its reason (`unsupported`: "no Simple Voice Chat build for
    NeoForge", ...), and `summary` says the same for the website (bundle.summarize()).
  * Moddy Friends (this repository's own mod, F16): from this repository's releases, tagged
    moddyfriends-<ver>-mc<mc> with the jar moddyfriends-<mc>-<ver>.jar (Port CI's, the version ladder's) or
    moddyfriends-<ver>+mc<mc>.jar (the retired interim workflow's, 2026-12-04), its sha512 computed here
    from the downloaded jar. FULL releases only: a version with none is left out ("Moddy Friends is not released for
    this version yet", unless a multiplayer mod is missing there too: that is then the reason). --interim also takes
    a pre-release where a version has no full release, and the bundle then says so (`interim`, F21); nothing else
    ever pins one. While Moddy Friends has no release for any version (counting
    pre-releases only with --interim), it stays a disabled slot and no version is left out for it.

Just Moddy (`solo`, #22): for every candidate version, friends or not, where Moddy has a FULL release: its newest,
and the NeoForge it was built on (as above). A version Play with friends supports takes its entry from `versions`
(the same NeoForge, Moddy = its full release), so the two kinds agree wherever both are offered.

--friends-from ID keeps bundle ID's Play with friends part exactly as it is (`mods`, `versions`, `unsupported`,
`interim`, `repositories`) and pins only Just Moddy: a new bundle that offers Just Moddy on more versions without
moving a single friends pin (2026-12-05.1 keeps 2026-12-04.2's interim 1.21.8 that way). --interim and --hold then
have nothing to do and are refused.

--hold KEY=VERSION pins a Modrinth mod (e4all, voicechat, automodpack) to that version_number on every Minecraft
version, as AutoModpack always is, with the reason recorded in its `why`: for an interim bundle, the versions the
interim release was tested with rather than whatever is newest that day.

--take SERIES=VERSION (moddy, isle or arena) pins that release, full or pre-release, as the `release` every installer
installs, on each version that has it (other versions keep their newest full release); the newest pre-release stays in
`prerelease`. It is the maintainer's choice of a whole ladder ahead of its full release (F26), so the bundle says so in
`interim`. A pin bump like this is checked by tools/pin-check.py, not the end-to-end test (F26).

--follow ID is what the unattended follow workflow runs (F27, tools/follow.py): bundle ID with only Moddy's and Moddy
Worlds' FULL releases followed. Everything that decides how friends connect is held exactly as ID has it: `mods`, every
version's multiplayer pins (e4all, Simple Voice Chat, AutoModpack, Moddy Friends), `unsupported`, `beta_only`, and the
set of Play with friends versions (none added, none removed). Per version, Moddy's and each world's `release` moves
only to a NEWER full release (never backwards, never to a pre-release: a pin chosen with --take stays until a full
release passes it); `prerelease` and `unknown` are held; NeoForge follows a moved Moddy (the version it was built on).
Just Moddy keeps its versions (plus a friends version that gains a full Moddy release) and follows the same rule.
`interim` is rewritten to say what is still a pre-release. Needs GitHub's release list (the API; in CI, its token).
--interim, --hold, --take, --no-worlds and --friends-from have nothing to do with it and are refused.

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
# version: one pinned version for every Minecraft version. skip: a word in version_number that marks a build for
# another platform (e4all publishes Android builds under the same loader).
MODS = {"e4all": {"name": "e4all", "modrinth": "e4all", "skip": "android"},
        "voicechat": {"name": "Simple Voice Chat", "modrinth": "simple-voice-chat"},
        "automodpack": {"name": "AutoModpack", "modrinth": "automodpack", "version": "5.0.0-rc.7",
                        "why": "F17: the version tested through e4all (2026-12-03), and the only one with a build for "
                               "every supported Minecraft version, 26.3 included; a beta"},
        "moddyfriends": {"name": "Moddy Friends", "github": B.FRIENDS_REPO}}
FRIENDS_WHY = {False: "F16: the join rule and Online Mode lock; enabled once it has a release in this repository's releases",
               True: "F16: the join rule and Online Mode lock, from this repository's full releases (a pre-release only "
                     "in an interim bundle, F21)"}
FRIENDS_ABSENT = "Moddy Friends is not released for this version yet"
# Moddy Friends' jar in a release: Port CI's (the version ladder's, the author's Gradle build: moddyfriends-<mc>-<ver>.jar)
# or the retired interim workflow's (moddyfriends-<ver>+mc<mc>.jar), the first one a release carries
FRIENDS_ASSETS = ("moddyfriends-{mc}-{ver}.jar", "moddyfriends-{ver}+mc{mc}.jar")
MODDY_REPO, WORLDS_REPO = B.TRUSTED_REPOS
# Port CI's release tags: <series>-<X.Y.Z>-mc<mc>, and <...>-rN for a port-only fix re-cut on one version (the
# same X.Y.Z and the same jar name; a higher N is the newer build).
TAG = re.compile(r"^(?P<series>[a-z]+)-(?P<ver>[0-9]+\.[0-9]+\.[0-9]+)-mc(?P<mc>[0-9]+(?:\.[0-9]+)+)(?:-r(?P<r>[0-9]+))?$")


def tag_key(m):
    """Orders two matched tags of one series and version: by X.Y.Z, then by the -rN re-cut (none is r1)."""
    return vkey(m["ver"]) + (int(m["r"] or 1),)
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


def modrinth_pin(get, slug, mc, version=None, skip=None):
    """The newest NeoForge build of `slug` for `mc`: a release, else a beta (only `version` when given; none whose
    version_number contains `skip`); None when there is none."""
    q = urllib.parse.urlencode({"loaders": json.dumps(["neoforge"]), "game_versions": json.dumps([mc])})
    vs = [v for v in jget(get, f"{MODRINTH}/project/{slug}/version?{q}")
          if mc in v.get("game_versions", []) and "neoforge" in v.get("loaders", [])
          and (version is None or v.get("version_number") == version)
          and not (skip and skip in v.get("version_number", ""))]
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


def why_left_out(pins, spec=None):
    """The reason a Minecraft version is not supported, from its pins ({key: pin or None}): "no Simple Voice Chat build
    for NeoForge", "no AutoModpack 5.0.0-rc.7 build for NeoForge", joined by "; "."""
    out = []
    for k, p in sorted(pins.items(), key=lambda kv: list(MODS).index(kv[0])):
        if "github" in MODS[k]:
            continue
        if p is None:
            m = (spec or MODS)[k]
            out.append(f"no {m['name']}{' ' + m['version'] if m.get('version') else ''} build for NeoForge")
    while len("; ".join(out)) > 120:        # the bundle's reasons are short sentences: the first ones that fit
        out.pop()
    if not out and "moddyfriends" in pins and pins["moddyfriends"] is None:
        out.append(FRIENDS_ABSENT)          # only when the multiplayer mods are all there: theirs is the first reason
    return "; ".join(out)


# ── NeoForge ───────────────────────────────────────────────────────────────────────────────────────────────────────
def neo_line(mc):
    p = mc.split(".")
    return ".".join(p[1:3]) if p[0] == "1" else ".".join((p + ["0"])[:3])


def neo_of(versions, mc):
    line = neo_line(mc) + "."
    return [v for v in versions if v.startswith(line) and re.fullmatch(r"[0-9.]+(-beta)?", v)
            and v[len(line):].split("-")[0].isdigit()]


def neo_beta_only(versions, mc):
    """True when NeoForge only ever had beta (test) releases for Minecraft `mc` (F24: such a version is never offered)."""
    mine = neo_of(versions, mc)
    return bool(mine) and all(v.endswith("-beta") for v in mine)


BETA_WHY = "only ever had a test version of NeoForge, so Moddy can't be added to it"


def neo_newest(versions, mc):
    mine = neo_of(versions, mc)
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


def asset_pin(gh, repo, rel, wants):
    """The release's asset named by the first of `wants` (one name, or names in order of preference) it carries."""
    wants = [wants] if isinstance(wants, str) else list(wants)
    a = next((a for w in wants for a in rel.get("assets", []) if a.get("name") == w), None)
    if not a:
        raise Fail(f"{repo} {rel['tag_name']}: no asset {' or '.join(wants)}")
    want = a["name"]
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
    fmts = [asset_fmt] if isinstance(asset_fmt, str) else list(asset_fmt)
    rels = gh.releases(repo)
    e = empty_entry()
    if rels is not None:
        best = {}
        for r in rels:
            m = TAG.match(r.get("tag_name", ""))
            if not m or r.get("draft") or m["series"] != name or m["mc"] != mc:
                continue
            kind = "prerelease" if r.get("prerelease") else "release"
            if kind not in best or tag_key(m) > tag_key(best[kind][2]):
                best[kind] = (m["ver"], r, m)
        if not best:
            return None
        for kind, (ver, rel, _) in best.items():
            e[kind] = {"version": ver, **asset_pin(gh, repo, rel, [f.format(ver=ver, mc=mc) for f in fmts])}
            if extra:
                e[kind].update(extra(rel["tag_name"]))
        return e
    found = sorted((m for m in (TAG.match(t) for t in gh.tags(repo)) if m and m["series"] == name and m["mc"] == mc),
                   key=tag_key, reverse=True)
    if not found:
        return None
    for m in found:
        ver, tag = m["ver"], m.group(0)
        status = gh.page_status(repo, tag)
        if status == "none":
            continue
        slot = {"full": "release", "pre": "prerelease", None: "unknown"}[status]
        if e[slot] is not None:
            continue
        data = None
        for f in fmts:
            asset = f.format(ver=ver, mc=mc)
            url = f"https://github.com/{repo}/releases/download/{tag}/{urllib.parse.quote(asset)}"
            data = gh.download(url)
            if data is not None:
                break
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


def friends_pin(gh, mc, interim):
    """Moddy Friends for Minecraft `mc` from this repository's releases: its newest full release, else (only with
    `interim`) its newest pre-release; None when there is none. A release whose flag could not be read (`unknown`)
    is never pinned. The sha512 is computed from the downloaded jar."""
    e = pins_for(gh, B.FRIENDS_REPO, "moddyfriends", mc, FRIENDS_ASSETS)
    if not e:
        return None
    if e["unknown"] and not e["release"]:
        gh.log(f"  {mc}: Moddy Friends {e['unknown']['version']}: whether it is a full release could not be read; not pinned")
    got = e["release"] or (e["prerelease"] if interim else None)
    if not got:
        return None
    data = gh.download(got["url"])
    if data is None:
        raise Fail(f"{B.FRIENDS_REPO} {got['tag']}: {got['asset']} cannot be downloaded")
    if len(data) != got["size"] or (got["sha256_source"] != "computed" and hashlib.sha256(data).hexdigest() != got["sha256"]):
        raise Fail(f"{B.FRIENDS_REPO} {got['tag']}: {got['asset']} is not the file the release lists")
    return {"tag": got["tag"], "version_number": got["version"], "filename": got["asset"], "url": got["url"],
            "size": len(data), "sha512": hashlib.sha512(data).hexdigest(), "prerelease": got is e["prerelease"]}


# ── the bundle ─────────────────────────────────────────────────────────────────────────────────────────────────────
def held(holds):
    """MODS with each {key: version_number} of `holds` pinned to that version (and why)."""
    out = {k: dict(m) for k, m in MODS.items()}
    for k, ver in (holds or {}).items():
        if "modrinth" not in out.get(k, {}):
            raise Fail(f"--hold {k}: not a Modrinth mod of the bundle ({', '.join(k for k in MODS if 'modrinth' in MODS[k])})")
        out[k]["version"] = ver
        out[k]["why"] = (f"held at {ver} (pin-bundle --hold): the version this bundle's Moddy Friends release was "
                         "tested with")
    return out


TAKE_SERIES = {"moddy": "moddingfromamod", "isle": "isle", "arena": "arena"}
TAKE_NAMES = {"moddy": "Moddy", "isle": "Moddy Worlds Isle", "arena": "Moddy Worlds Arena"}


def take_pin(gh, repo, name, mc, asset_fmt, ver, extra=None):
    """The pin of release <name>-<ver>-mc<mc> (a full release or a pre-release), or None when there is no such
    release; --take puts it in the `release` slot. Needs GitHub's release list (the API)."""
    rels = gh.releases(repo)
    if rels is None:
        raise Fail(f"--take {name}={ver}: GitHub's release list for {repo} could not be read")
    tag = f"{name}-{ver}-mc{mc}"
    rel = next((r for r in rels if r.get("tag_name") == tag and not r.get("draft")), None)
    if rel is None:
        return None
    p = {"version": ver, **asset_pin(gh, repo, rel, [asset_fmt.format(ver=ver, mc=mc)])}
    if extra:
        p.update(extra(tag))
    return p


def apply_take(e, pin):
    """Entry `e` with `pin` as its release (the newest pre-release kept as it was); a new entry when `e` is None."""
    e = dict(e) if e else empty_entry()
    e["release"] = pin
    return e


def build(get, bid, worlds=True, log=print, git=run_git, interim=False, holds=None, take=None):
    take = take or {}
    taken = {k: [] for k in take}
    mods_spec = held(holds)
    gh = GitHub(get, git, log)
    mcs = game_versions(get)
    friends = {mc: friends_pin(gh, mc, interim) for mc in mcs}
    with_friends = any(friends.values())
    if not with_friends:
        log(f"  Moddy Friends: no {'release' if interim else 'full release'} for any version; a disabled slot")
    neos = re.findall(r"<version>([^<]+)</version>", get(NEO_META).decode("utf-8", "replace"))
    versions, unsupported = {}, {}
    beta = [mc for mc in mcs if neo_beta_only(neos, mc)]
    for mc in mcs:
        if mc in beta:
            log(f"  {mc}: left out (NeoForge only ever had a beta for it)")
            unsupported[mc] = BETA_WHY
            continue
        mods = {}
        for k, m in mods_spec.items():
            if "github" in m:
                if with_friends:
                    mods[k] = friends[mc]
            elif m.get("enabled", True):
                mods[k] = modrinth_pin(get, m["modrinth"], mc, m.get("version"), m.get("skip"))
        why = why_left_out(mods, mods_spec)
        if why:
            log(f"  {mc}: left out ({why})")
            unsupported[mc] = why
            continue
        md = pins_for(gh, MODDY_REPO, "moddingfromamod", mc, "moddingfromamod-{ver}+mc{mc}.jar")
        if "moddy" in take:
            tp = take_pin(gh, MODDY_REPO, "moddingfromamod", mc, "moddingfromamod-{ver}+mc{mc}.jar", take["moddy"])
            if tp:
                md = apply_take(md, tp)
                taken["moddy"].append(mc)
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
                if w in take:
                    tp = take_pin(gh, WORLDS_REPO, w, mc, "moddy" + w + "-{ver}+mc{mc}.jar", take[w], core_of(gh, w))
                    if tp:
                        p = apply_take(p, tp)
                        taken[w].append(mc)
                wd[w] = p or empty_entry()
        versions[mc] = {"neoforge": neo, "neoforge_from": src, "mods": mods, "moddy": md, "worlds": wd}
        log(f"  {mc}: NeoForge {neo}; " + "; ".join(f"{MODS[k]['name']} {p['version_number']} "
                                                     f"({p.get('channel') or ('pre-release' if p['prerelease'] else 'release')})"
                                                     for k, p in sorted(mods.items()))
            + f"; Moddy {pin_word(md)}" + ("; Worlds " + ", ".join(f"{w} {pin_word(e)}" for w, e in wd.items()) if wd else ""))
    mods = {k: {f: v for f, v in m.items() if f != "skip"} for k, m in mods_spec.items()}
    mods["moddyfriends"]["why"] = FRIENDS_WHY[with_friends]
    if not with_friends:
        mods["moddyfriends"]["enabled"] = False
    b = {"schema": B.SCHEMA, "id": bid, "repositories": {"moddy": MODDY_REPO, "worlds": WORLDS_REPO},
         "mods": mods, "versions": versions, "unsupported": unsupported, "beta_only": beta}
    pre = sorted({(v["mods"]["moddyfriends"]["version_number"], mc) for mc, v in versions.items()
                  if (v["mods"].get("moddyfriends") or {}).get("prerelease")}, key=lambda t: (vkey(t[0]), vkey(t[1])))
    why = []
    if pre:
        why.append(f"Moddy Friends {', '.join(sorted({v for v, _ in pre}, key=vkey))} for "
                   f"{', '.join(mc for _, mc in pre)} is a pre-release, pinned until the version ladder's full "
                   "releases replace it (F21)")
    for k in sorted(take):
        if not taken[k]:
            raise Fail(f"--take {k}={take[k]}: no such release for any version this bundle supports")
        log(f"  --take {k}={take[k]}: pinned as the release on {', '.join(sorted(taken[k], key=vkey))}")
    if take:
        why.append(", ".join(f"{TAKE_NAMES[k]} {take[k]}" for k in sorted(take))
                   + " chosen by the maintainer ahead of a full release (F26)")
    if why:
        b["interim"] = "; ".join(why)
    b["solo"] = solo_part(gh, [mc for mc in mcs if mc not in beta], versions)
    b["summary"] = B.summarize(b)
    return B.validate(json.loads(json.dumps(b)))


def solo_part(gh, mcs, versions, log=None):
    """Just Moddy's versions (#22): {mc: {"neoforge", "neoforge_from", "moddy": its newest full release}} for every
    candidate version where Moddy has a full release; a version of `versions` (Play with friends) takes its entry from
    there, so the two kinds agree."""
    log = log or gh.log
    out = {}
    for mc in mcs:
        v = versions.get(mc)
        if v is not None:
            rel = (v.get("moddy") or {}).get("release")
            if rel:
                out[mc] = {"neoforge": v["neoforge"], "neoforge_from": v["neoforge_from"], "moddy": rel}
                log(f"  {mc}: Just Moddy as Play with friends: NeoForge {v['neoforge']}, Moddy {rel['version']}")
            continue
        md = pins_for(gh, MODDY_REPO, "moddingfromamod", mc, "moddingfromamod-{ver}+mc{mc}.jar")
        rel = (md or {}).get("release")
        if not rel:
            continue
        neo = props(gh.file_at(MODDY_REPO, rel["tag"], "gradle.properties")).get("neo_version")
        if not neo:
            log(f"  {mc}: Moddy {rel['version']} names no neo_version; Just Moddy not offered")
            continue
        out[mc] = {"neoforge": neo, "neoforge_from": f"Moddy {rel['tag']}", "moddy": dict(rel)}
        log(f"  {mc}: Just Moddy only: NeoForge {neo}, Moddy {rel['version']}")
    return out


def build_solo(get, bid, base, log=print, git=run_git):
    """Bundle `bid`: `base`'s Play with friends part unchanged, and Just Moddy pinned afresh (--friends-from)."""
    gh = GitHub(get, git, log)
    mcs = sorted(set(game_versions(get)) | set(base["versions"]) | set(base.get("unsupported") or {}), key=vkey)
    b = {k: json.loads(json.dumps(base[k])) for k in ("schema", "repositories", "mods", "versions", "unsupported",
                                                      "interim", "beta_only") if k in base}
    b["id"] = bid
    b["solo"] = solo_part(gh, [mc for mc in mcs if mc not in B.beta_only(b)], b["versions"], log)
    b["summary"] = B.summarize(b)
    return B.validate(json.loads(json.dumps(b)))


# ── --follow (F27) ──────────────────────────────────────────────────────────────────────────────────────────────────
def forward(old, new):
    """`new` when it is a newer version than `old` (or there is no `old`), else `old`: a pin never moves backwards."""
    if new and (not old or vkey(new["version"]) > vkey(old["version"])):
        return new
    return old


def is_pre(gh, repo, tag):
    """True when the release `tag` of `repo` is a pre-release (from the API's release list)."""
    return any(r.get("tag_name") == tag and r.get("prerelease") for r in gh.releases(repo) or [])


def newest_full(gh, repo, name, mc, asset_fmt, extra=None):
    """The newest FULL release pin of series `name` for `mc` (never a pre-release), or None."""
    return (pins_for(gh, repo, name, mc, asset_fmt, extra) or {}).get("release")


def build_follow(get, bid, base, log=print, git=run_git):
    """Bundle `bid`: `base` with Moddy's and Moddy Worlds' newer full releases followed, and nothing else moved
    (--follow; see the module's docstring)."""
    gh = GitHub(get, git, log)
    for repo in (MODDY_REPO, WORLDS_REPO, B.FRIENDS_REPO):
        if gh.releases(repo) is None:
            raise Fail(f"--follow: GitHub's release list for {repo} could not be read (set GITHUB_TOKEN)")
    b = {k: json.loads(json.dumps(base[k])) for k in ("schema", "repositories", "mods", "versions", "unsupported",
                                                      "beta_only") if k in base}
    b["id"] = bid
    moddy_fmt = "moddingfromamod-{ver}+mc{mc}.jar"
    kept_pre = {}                                  # TAKE_NAMES key -> {version}: a held release that is a pre-release

    def follow_entry(e, repo, series, key, mc, fmt, extra=None):
        e = dict(e) if e else None
        old = (e or {}).get("release")
        new = forward(old, newest_full(gh, repo, series, mc, fmt, extra))
        if new is not old:
            log(f"  {mc}: {TAKE_NAMES[key]} {old['version'] if old else 'none'} -> {new['version']}")
            e = e or empty_entry()
            e["release"] = new
        elif old and is_pre(gh, repo, old["tag"]):
            kept_pre.setdefault(key, set()).add(old["version"])
        return e, new is not old

    for mc in B.invite.sorted_mc(b["versions"]):
        v = b["versions"][mc]
        md, moved = follow_entry(v.get("moddy"), MODDY_REPO, "moddingfromamod", "moddy", mc, moddy_fmt)
        v["moddy"] = md
        if moved:
            neo = props(gh.file_at(MODDY_REPO, md["release"]["tag"], "gradle.properties")).get("neo_version")
            if neo:
                v["neoforge"], v["neoforge_from"] = neo, f"Moddy {md['release']['tag']}"
        if v.get("worlds") is not None:
            for w in ("isle", "arena"):
                e, _ = follow_entry(v["worlds"].get(w), WORLDS_REPO, w, w, mc, "moddy" + w + "-{ver}+mc{mc}.jar",
                                    core_of(gh, w))
                v["worlds"][w] = e or empty_entry()
    solo = {}
    base_solo = B.solo_versions(base)
    for mc in B.invite.sorted_mc(set(base_solo) | set(b["versions"])):
        v = b["versions"].get(mc)
        if v is not None:
            rel = (v.get("moddy") or {}).get("release")
            if rel:
                solo[mc] = {"neoforge": v["neoforge"], "neoforge_from": v["neoforge_from"], "moddy": rel}
            continue
        e = json.loads(json.dumps(base_solo[mc]))
        new = forward(e["moddy"], newest_full(gh, MODDY_REPO, "moddingfromamod", mc, moddy_fmt))
        if new is not e["moddy"]:
            neo = props(gh.file_at(MODDY_REPO, new["tag"], "gradle.properties")).get("neo_version")
            if neo:
                log(f"  {mc}: Just Moddy: Moddy {e['moddy']['version']} -> {new['version']}")
                e = {"neoforge": neo, "neoforge_from": f"Moddy {new['tag']}", "moddy": new}
            else:
                log(f"  {mc}: Moddy {new['version']} names no neo_version; Just Moddy kept at {e['moddy']['version']}")
        elif is_pre(gh, MODDY_REPO, e["moddy"]["tag"]):
            kept_pre.setdefault("moddy", set()).add(e["moddy"]["version"])
        solo[mc] = e
    b["solo"] = solo
    why = []
    pre = sorted({(v["mods"]["moddyfriends"]["version_number"], mc) for mc, v in b["versions"].items()
                  if (v["mods"].get("moddyfriends") or {}).get("prerelease")}, key=lambda t: (vkey(t[0]), vkey(t[1])))
    if pre:
        why.append(f"Moddy Friends {', '.join(sorted({v for v, _ in pre}, key=vkey))} for "
                   f"{', '.join(mc for _, mc in pre)} is a pre-release, pinned until the version ladder's full "
                   "releases replace it (F21)")
    if kept_pre:
        why.append(", ".join(f"{TAKE_NAMES[k]} {', '.join(sorted(kept_pre[k], key=vkey))}" for k in sorted(kept_pre))
                   + " chosen by the maintainer ahead of a full release (F26)")
    if why:
        b["interim"] = "; ".join(why)
    b["summary"] = B.summarize(b)
    return B.validate(json.loads(json.dumps(b)))


def pin_word(e):
    if not e:
        return "none"
    for slot, word in (("release", ""), ("unknown", " (full/pre-release unknown)"), ("prerelease", " (pre-release only)")):
        if e.get(slot):
            return e[slot]["version"] + word
    return "none"


def next_id(out_dir, date, also=()):
    """The next id of `date` after every bundle in `out_dir` and every id in `also` (the published one)."""
    ns = [int(i.split(".")[1]) for i in list(B.local_ids(out_dir)) + [x for x in also if x]
          if i.startswith(date + ".")]
    return f"{date}.{max(ns) + 1 if ns else 1}"


def published_id(get):
    """The id of the bundle current.json holds, or None (nothing published, or no answer). The follow workflow
    publishes without committing (F27), so a new id must also come after the published one, or a bundle made here
    could take an id already on the release."""
    try:
        return B.parse(get(B.CURRENT_URL).decode("utf-8"))["id"]
    except (OSError, ValueError, KeyError, B.BadBundle):
        return None


def same(a, b):
    return {**a, "id": ""} == {**b, "id": ""}


def main(argv=None, get=http_get, log=print):
    ap = argparse.ArgumentParser(description="Pin the multiplayer bundle.")
    ap.add_argument("--out-dir", default=str(ROOT / "bundles"))
    ap.add_argument("--date", default=datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d"))
    ap.add_argument("--no-worlds", action="store_true", help="do not pin Moddy Worlds (worlds: null)")
    ap.add_argument("--interim", action="store_true",
                    help="pin Moddy Friends' newest pre-release where a version has no full release (an interim "
                         "bundle, F21; it says so)")
    ap.add_argument("--hold", action="append", default=[], metavar="KEY=VERSION",
                    help="pin a Modrinth mod to this version_number on every Minecraft version (e.g. e4all=2.5.5-neoforge)")
    ap.add_argument("--friends-from", metavar="ID",
                    help="keep bundle ID's Play with friends pins exactly, and pin only Just Moddy (#22)")
    ap.add_argument("--take", action="append", default=[], metavar="SERIES=VERSION",
                    help="pin this release of moddy, isle or arena as the release on every version that has it, "
                         "even a pre-release (the maintainer's choice ahead of a full release; an interim bundle, F26)")
    ap.add_argument("--follow", metavar="ID",
                    help="bundle ID with only Moddy's and Moddy Worlds' newer full releases followed, everything that "
                         "decides how friends connect held exactly (F27: the unattended follow workflow)")
    ap.add_argument("--force", action="store_true", help="write even when the newest bundle says the same")
    ap.add_argument("--print", action="store_true", help="print the bundle, write nothing")
    a = ap.parse_args(argv)
    if not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", a.date):
        ap.error("--date is YYYY-MM-DD")
    holds = {}
    for h in a.hold:
        k, sep, ver = h.partition("=")
        if not sep or not ver or not re.fullmatch(r"[a-z0-9_]+", k):
            ap.error(f"--hold {h!r}: want KEY=VERSION")
        holds[k] = ver
    take = {}
    for h in a.take:
        k, sep, ver = h.partition("=")
        if not sep or k not in TAKE_SERIES or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", ver):
            ap.error(f"--take {h!r}: want moddy|isle|arena=X.Y.Z")
        take[k] = ver
    out = pathlib.Path(a.out_dir)
    bid = next_id(out, a.date, [published_id(get)])
    if a.friends_from and (a.interim or holds or a.no_worlds or take):
        ap.error("--friends-from keeps that bundle's friends pins: --interim, --hold, --take and --no-worlds have nothing to do")
    if a.follow and (a.friends_from or a.interim or holds or a.no_worlds or take):
        ap.error("--follow holds every friends pin and follows full releases only: --friends-from, --interim, --hold, "
                 "--take and --no-worlds have nothing to do")
    if a.no_worlds and any(k in take for k in ("isle", "arena")):
        ap.error("--take isle/arena pins Moddy Worlds: not with --no-worlds")
    try:
        if a.follow:
            base = B.load_local(a.follow, out)
            if base is None:
                raise Fail(f"--follow {a.follow}: no such bundle in {out}")
            b = build_follow(get, bid, base, log)
        elif a.friends_from:
            base = B.load_local(a.friends_from, out)
            if base is None:
                raise Fail(f"--friends-from {a.friends_from}: no such bundle in {out}")
            b = build_solo(get, bid, base, log)
        else:
            b = build(get, bid, not a.no_worlds, log, interim=a.interim, holds=holds, take=take)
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
    log(f"pin-bundle: wrote {p} (Play with friends: {', '.join(B.invite.sorted_mc(b['versions']))}; "
        f"Just Moddy: {', '.join(B.solo_versions(b))}; "
        f"sha256 {hashlib.sha256(text.encode('utf-8')).hexdigest()[:16]})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
