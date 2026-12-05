#!/usr/bin/env python3
"""The installer's release check (docs/DECISIONS.md F28): the logic of .github/workflows/release-check.yml.

    python3 tools/release-check.py fetch --tag vX.Y.Z --out DIR
    python3 tools/release-check.py verify-install --minecraft-dir DIR --mc VERSION [--bundle FILE]
    python3 tools/release-check.py promote --tag vX.Y.Z (--played-by LOGIN | --check-run URL --from-sha SHA)
    python3 tools/release-check.py red --tag vX.Y.Z --why TEXT [--run-url URL]
    python3 tools/release-check.py green --tag vX.Y.Z [--run-url URL]

`fetch` downloads a PUBLISHED release's files, from its github.com download URLs as a player's browser or paste line
does (never the API, never a file built in the run), into DIR: SHA256SUMS, then every file it lists, each checked against
it; the installer's own files (the jar, the three downloads, install.sh, install.ps1) must be among them.

`verify-install` judges a real headless Just Moddy install (`solo --mc VERSION --yes --minecraft-dir DIR`, run by the
released jar against the published bundle): the bundle is the one the install's state file names, downloaded from the
`bundles` release (bundle-<id>.json, published bundles are never replaced), or FILE. The launcher profile "moddy-solo-<mc>" points at
instances/moddy-solo-<mc> and at the NeoForge version the bundle pins, that version's folder and json are in versions/,
and the Moddy jar in the profile's mods/ has the bundle's sha256.

`promote` makes the pre-release TAG a full release and the latest (releases/latest/download/... resolves only full
releases), and adds one line to its notes saying who signed it off: a person (`--played-by`, the owner's manual
promote in release.yml) or the release check (`--check-run`, its run's URL). It refuses a tag that is not vX.Y.Z, not on
main, or not a pre-release; with `--check-run` it also refuses when the workflow's own commit (`--from-sha`) is not on
main, so a run from a branch never promotes. Needs a checkout with main's history (origin/main) and the tag.

`red` opens the one `release-red` issue, or comments on it (the same cause is not said twice); `green` closes it, saying
which release passed.

GitHub is reached through the `gh` CLI (GH_TOKEN). Exit 0 done, 1 failed, 2 usage.
"""
import argparse
import datetime
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from moddy_friends import bundle as B  # noqa: E402

REPO = B.FRIENDS_REPO
LABEL = "release-red"
TAG_RE = re.compile(r"^v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$")
LOGIN_RE = re.compile(r"^[A-Za-z0-9](-?[A-Za-z0-9]){0,38}$")
RUN_RE = re.compile(r"^https://github\.com/" + re.escape(REPO) + r"/actions/runs/[0-9]+(/attempts/[0-9]+)?$")


def log(*a):
    print("release-check:", *a, flush=True)


class Fail(Exception):
    pass


# ── the outside world, behind functions a test replaces ────────────────────────────────────────────────────────────
def gh(args, data=None):
    """`gh ARGS`. -> its stdout, parsed as JSON when it is JSON, else the text."""
    r = subprocess.run(["gh"] + list(args), input=data, capture_output=True, text=True, encoding="utf-8")
    if r.returncode:
        raise Fail(f"gh {' '.join(args[:3])}: {(r.stderr or r.stdout).strip()[-300:]}")
    out = r.stdout.strip()
    try:
        return json.loads(out) if out else None
    except ValueError:
        return out


def on_main(ref, cwd=ROOT):
    """True when commit `ref` is on origin/main."""
    r = subprocess.run(["git", "merge-base", "--is-ancestor", ref, "origin/main"], cwd=str(cwd),
                       capture_output=True, text=True, encoding="utf-8")
    if r.returncode not in (0, 1):
        raise Fail(f"git merge-base {ref}: {(r.stderr or r.stdout).strip()[-300:]}")
    return r.returncode == 0


def http_get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "moddy-friends-release-check"})
    with urllib.request.urlopen(req, timeout=300) as r:
        return r.read()


class World:
    """Everything this tool touches outside its own process; the tests give it fakes."""

    def __init__(self, gh=gh, on_main=on_main, today=None, get=http_get):
        self.gh, self.on_main, self.get = gh, on_main, get
        self.today = today or (lambda: datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d"))


# ── the release's files ────────────────────────────────────────────────────────────────────────────────────────────
FILES = ("moddy-friends.jar", "Moddy-Friends-Windows.zip", "Moddy-Friends-macOS.zip", "Moddy-Friends-Linux.tar.gz",
         "install.sh", "install.ps1")
NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._+-]*$")


def download_url(tag):
    return f"https://github.com/{REPO}/releases/download/{tag}"


def fetch(w, tag, out):
    """Downloads release `tag`'s published files into `out`, each checked against its SHA256SUMS. -> {name: sha256}."""
    if not TAG_RE.match(tag or ""):
        raise Fail(f"not a release tag: {tag}")
    out = pathlib.Path(out)
    out.mkdir(parents=True, exist_ok=True)
    base = download_url(tag)
    raw = w.get(f"{base}/SHA256SUMS")
    sums = {}
    for line in raw.decode("utf-8").splitlines():
        if not line.strip():
            continue
        m = re.match(r"^([0-9a-f]{64})  (\S+)$", line)
        if not m or not NAME_RE.match(m.group(2)):
            raise Fail(f"SHA256SUMS: not a sum line: {line!r}")
        sums[m.group(2)] = m.group(1)
    missing = [f for f in FILES if f not in sums]
    if missing:
        raise Fail(f"{tag}'s SHA256SUMS lists no " + ", ".join(missing))
    (out / "SHA256SUMS").write_bytes(raw)
    for name in sorted(sums):
        data = w.get(f"{base}/{name}")
        if hashlib.sha256(data).hexdigest() != sums[name]:
            raise Fail(f"{name}: the published file does not match {tag}'s SHA256SUMS")
        (out / name).write_bytes(data)
        log(f"{name}: {len(data)} bytes, sha256 ok")
    return sums


def installed_bundle(w, mcdir, mc):
    """The published bundle the Just Moddy install of `mc` in `mcdir` was made from (its state file names it)."""
    st = pathlib.Path(mcdir) / "instances" / f"moddy-solo-{mc}" / ".moddy-friends.json"
    try:
        with open(st, encoding="utf-8") as f:
            bid = json.load(f).get("bundle")
    except (OSError, ValueError) as e:
        raise Fail(f"the install's state file {st}: {e}")
    if not isinstance(bid, str) or not re.match(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}\.[0-9]+$", bid):
        raise Fail(f"the install's state file names no bundle id: {bid!r}")
    return json.loads(w.get(f"{B.DOWNLOADS}bundle-{bid}.json").decode("utf-8"))


# ── the install ────────────────────────────────────────────────────────────────────────────────────────────────────
def sha256(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def verify_install(mcdir, mc, bundle):
    """-> the problems with a Just Moddy install of `mc` in `mcdir` against `bundle` (empty: it is all there)."""
    mcdir = pathlib.Path(mcdir).resolve()
    entry = B.solo_versions(bundle).get(mc)
    if entry is None:
        return [f"bundle {bundle.get('id')} offers no Just Moddy for Minecraft {mc}"]
    neo, moddy = entry["neoforge"], entry["moddy"]
    vid = "neoforge-" + neo
    pid = "moddy-solo-" + mc
    game = mcdir / "instances" / pid
    probs = []
    try:
        with open(mcdir / "launcher_profiles.json", encoding="utf-8") as f:
            profiles = (json.load(f).get("profiles") or {})
    except (OSError, ValueError) as e:
        profiles = {}
        probs.append(f"launcher_profiles.json: {e}")
    prof = profiles.get(pid)
    if prof is None:
        probs.append(f"no launcher profile {pid}")
    else:
        if prof.get("lastVersionId") != vid:
            probs.append(f"profile {pid} runs {prof.get('lastVersionId')!r}, not {vid}")
        gd = prof.get("gameDir")
        if not gd or pathlib.Path(gd).resolve() != game.resolve():
            probs.append(f"profile {pid} has game folder {gd!r}, not {game}")
    vdir = mcdir / "versions" / vid
    if not (vdir / f"{vid}.json").is_file():
        probs.append(f"no NeoForge version folder {vdir} with {vid}.json")
    jar = game / "mods" / moddy["asset"]
    if not jar.is_file():
        probs.append(f"no Moddy jar {jar}")
    elif sha256(jar) != moddy["sha256"]:
        probs.append(f"{jar} is not the bundle's Moddy {moddy['version']} (sha256 differs)")
    return probs


# ── the release ────────────────────────────────────────────────────────────────────────────────────────────────────
def release(w, tag):
    try:
        return w.gh(["api", f"repos/{REPO}/releases/tags/{tag}"])
    except Fail:
        raise Fail(f"no release {tag}")


def promote(w, tag, played_by=None, check_run=None, from_sha=None):
    """Makes the pre-release `tag` a full release and the latest, with a sign-off line. -> the release's URL."""
    if not TAG_RE.match(tag or ""):
        raise Fail(f"not a release tag: {tag}")
    if bool(played_by) == bool(check_run):
        raise Fail("name exactly one sign-off: --played-by LOGIN or --check-run URL")
    if played_by:
        if not LOGIN_RE.match(played_by):
            raise Fail("played_by must be a GitHub login")
        by = f"@{played_by}"
    else:
        if not RUN_RE.match(check_run):
            raise Fail(f"--check-run must be a run of {REPO}: {check_run}")
        if not from_sha or not w.on_main(from_sha):
            raise Fail("the release check ran from a commit that is not on main: it promotes nothing")
        by = f"the release check ({check_run})"
    if not w.on_main(f"refs/tags/{tag}^{{commit}}"):
        raise Fail(f"{tag} is not on main")
    rel = release(w, tag)
    if not rel.get("prerelease"):
        raise Fail(f"{tag} is a full release already")
    body = (rel.get("body") or "").rstrip("\n")
    body += f"\n\nPromoted to a full release on {w.today()}, signed off by {by}.\n"
    w.gh(["api", "-X", "PATCH", f"repos/{REPO}/releases/{rel['id']}", "-F", "prerelease=false",
          "-f", "make_latest=true", "-f", f"body={body}"])
    after = release(w, tag)
    if after.get("prerelease"):
        raise Fail(f"{tag} is still a pre-release")
    log(f"promoted {tag}, signed off by {by}: {after.get('html_url')}")
    return after.get("html_url")


# ── the issue ──────────────────────────────────────────────────────────────────────────────────────────────────────
def open_issue(w):
    got = w.gh(["api", f"repos/{REPO}/issues?labels={LABEL}&state=open&per_page=10"]) or []
    return got[0] if got else None


def red(w, tag, why, run_url=""):
    """Opens the one `release-red` issue, or comments on it; the same cause as its last word is not said again."""
    mark = "<!-- release-why " + hashlib.sha256(f"{tag}\n{why.strip()}".encode("utf-8")).hexdigest()[:16] + " -->"
    body = (f"The release check (docs/DECISIONS.md F28) did not pass for the installer pre-release {tag}: it is not "
            f"promoted, and players keep the latest full release.\n\n{why}\n\n"
            + (f"Run: {run_url}\n\n" if run_url else "")
            + "This issue closes itself when a later release check passes.\n" + mark)
    issue = open_issue(w)
    if issue:
        last = issue.get("body") or ""
        n = issue.get("comments") or 0
        if n:
            got = w.gh(["api", f"repos/{REPO}/issues/{issue['number']}/comments?per_page=100&page={(n - 1) // 100 + 1}"])
            last = (got or [{}])[-1].get("body") or last
        if mark in last:
            log(f"issue #{issue['number']} already says this")
            return issue["number"]
        w.gh(["api", "-X", "POST", f"repos/{REPO}/issues/{issue['number']}/comments", "-f", f"body={body}"])
        log(f"updated issue #{issue['number']}")
        return issue["number"]
    try:
        w.gh(["api", "-X", "POST", f"repos/{REPO}/labels", "-f", f"name={LABEL}", "-f", "color=d73a4a",
              "-f", "description=The installer's release check did not pass (F28)"])
    except Fail:
        pass                                      # the label is there already
    got = w.gh(["api", "-X", "POST", f"repos/{REPO}/issues", "-f", "title=release check: an installer release is red",
                "-f", f"body={body}", "-f", f"labels[]={LABEL}"])
    log(f"opened issue #{got['number']}")
    return got["number"]


def green(w, tag, run_url=""):
    issue = open_issue(w)
    if issue:
        what = f"The release check passed for {tag}." + (f" Run: {run_url}" if run_url else "")
        w.gh(["api", "-X", "POST", f"repos/{REPO}/issues/{issue['number']}/comments", "-f", f"body={what}"])
        w.gh(["api", "-X", "PATCH", f"repos/{REPO}/issues/{issue['number']}", "-f", "state=closed"])
        log(f"closed issue #{issue['number']}")


def main(argv=None, w=None):
    ap = argparse.ArgumentParser(prog="release-check.py", description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    fe = sub.add_parser("fetch")
    fe.add_argument("--tag", required=True)
    fe.add_argument("--out", required=True)
    v = sub.add_parser("verify-install")
    v.add_argument("--minecraft-dir", required=True)
    v.add_argument("--mc", required=True)
    v.add_argument("--bundle", default="", help="the bundle file (default: the published one the state file names)")
    p = sub.add_parser("promote")
    p.add_argument("--tag", required=True)
    p.add_argument("--played-by", default="")
    p.add_argument("--check-run", default="")
    p.add_argument("--from-sha", default="")
    r = sub.add_parser("red")
    r.add_argument("--tag", required=True)
    r.add_argument("--why", required=True)
    r.add_argument("--run-url", default="")
    g = sub.add_parser("green")
    g.add_argument("--tag", required=True)
    g.add_argument("--run-url", default="")
    a = ap.parse_args(argv)
    w = w or World()
    try:
        if a.cmd == "fetch":
            fetch(w, a.tag, a.out)
        elif a.cmd == "verify-install":
            if a.bundle:
                with open(a.bundle, encoding="utf-8") as f:
                    b = json.load(f)
            else:
                b = installed_bundle(w, a.minecraft_dir, a.mc)
            probs = verify_install(a.minecraft_dir, a.mc, b)
            for s in probs:
                log("FAIL " + s)
            if probs:
                return 1
            log(f"PASS Just Moddy {a.mc} from bundle {b.get('id')}: profile, NeoForge and Moddy are there")
        elif a.cmd == "promote":
            promote(w, a.tag, a.played_by or None, a.check_run or None, a.from_sha or None)
        elif a.cmd == "red":
            red(w, a.tag, a.why, a.run_url)
        else:
            green(w, a.tag, a.run_url)
    except Fail as e:
        log(str(e))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
