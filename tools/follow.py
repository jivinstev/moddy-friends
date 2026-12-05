#!/usr/bin/env python3
"""Follow Moddy's and Moddy Worlds' full releases, unattended (F27): the logic of .github/workflows/follow.yml.

    python3 tools/follow.py candidate [--out DIR]          what to do this run (one JSON line; GITHUB_OUTPUT too)
    python3 tools/follow.py publish --bundle ID [--file PATH] [--base ID] [--run-url URL]
    python3 tools/follow.py bootstrap [--run-url URL]      publish the newest committed bundle, and every committed one
    python3 tools/follow.py red --why TEXT [--run-url URL]  open or update the one `follow-red` issue
    python3 tools/follow.py green --why TEXT               close it, saying why (a run that found nothing to do)
    python3 tools/follow.py keepalive                      keep the scheduled workflow from being disabled

What players install from is current.json on this repository's rolling release `bundles` (the PUBLISHED bundle);
every bundle ever published is there too, as bundle-<id>.json, and none is ever deleted (invitations name them).

`candidate` builds `tools/pin-bundle.py --follow <newest committed bundle>` into bundles/ (full releases only; the
multiplayer mods, Moddy Friends and the set of versions held exactly) and compares the result with the PUBLISHED
bundle (tools/pin-check.py's plan):
  kind "none"        nothing a player installs moved: stop quietly (a candidate file it wrote is removed);
  kind "pins"        only Moddy, Moddy Worlds, NeoForge or Just Moddy pins moved: run the pin check on `versions`,
                     then `publish` (a newest committed bundle that only moves pins, not yet published, goes the same
                     way, with nothing to commit);
  kind "e2e"         the newest committed bundle changes how friends connect compared with the published one (a
                     bundle merged by a person): the end-to-end test is for it (F26), and a person publishes it
                     (`bootstrap`, the workflow's publish_committed input); `red` says so;
  kind "unpublished" nothing is published yet: run `bootstrap` once; `red` says so.
`--out DIR` gets a copy of the candidate bundle (the workflow's artifact).

`publish` puts bundle ID into bundles/ (from --file), refuses when main moved on (its newest committed bundle is no
longer --base and no longer ID), and when the file is new to main: regenerates README's "Supported versions" section
(bundle.summary_markdown), commits both and pushes to main. Then it uploads bundle-<ID>.json to the `bundles` release
(made, when missing, as a pre-release that is never the latest, so releases/latest stays the newest promoted
installer), and replaces current.json with it (uploaded under a temporary name, then renamed: current.json is missing
for only a moment). An existing bundle-<ID>.json with other bytes is refused, never replaced. Then it closes the
`follow-red` issue.

GitHub is reached through the `gh` CLI (GH_TOKEN) and current.json by a plain download. Exit 0 done, 1 failed, 2 usage.
"""
import argparse
import hashlib
import importlib.util
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from moddy_friends import bundle as B  # noqa: E402

REPO = B.FRIENDS_REPO
TAG = B.BUNDLES_TAG
LABEL = "follow-red"
WORKFLOW = "follow.yml"
RELEASE_NAME = "Bundles (what the installer installs)"
RELEASE_BODY = ("What Moddy Friends installs: `current.json` is the bundle the installer reads when it runs, and every "
                "`bundle-<id>.json` ever published stays here, because invitations name them. Published by "
                ".github/workflows/follow.yml (docs/DECISIONS.md F27). A pre-release on purpose: the latest release is "
                "always the newest installer.")
README_MARK = "## Supported versions"


def load_tool(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), ROOT / "tools" / f"{name}.py")
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def log(*a):
    print("follow:", *a, flush=True)


class Fail(Exception):
    pass


# ── the outside world, behind functions a test replaces ────────────────────────────────────────────────────────────
def gh(args, data=None):
    """`gh ARGS` (stdin `data`). -> its stdout, parsed as JSON when it is JSON, else the text."""
    r = subprocess.run(["gh"] + list(args), input=data, capture_output=True, text=True, encoding="utf-8")
    if r.returncode:
        raise Fail(f"gh {' '.join(args[:3])}: {(r.stderr or r.stdout).strip()[-300:]}")
    out = r.stdout.strip()
    try:
        return json.loads(out) if out else None
    except ValueError:
        return out


def http_get(url):
    """The bytes at `url`, or None for a 404."""
    req = urllib.request.Request(url, headers={"User-Agent": "moddy-friends-follow"})
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            return r.read()
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def git(args, cwd=ROOT):
    r = subprocess.run(["git"] + list(args), cwd=str(cwd), capture_output=True, text=True, encoding="utf-8")
    if r.returncode:
        raise Fail(f"git {args[0]}: {(r.stderr or r.stdout).strip()[-300:]}")
    return r.stdout


class World:
    """Everything follow.py touches outside its own checkout; the tests give it fakes."""

    def __init__(self, gh=gh, get=http_get, git=git, root=ROOT, pin_main=None):
        self.gh, self.get, self.git, self.root = gh, get, git, pathlib.Path(root)
        self.pin_main = pin_main

    @property
    def bundles(self):
        return self.root / "bundles"


# ── the published bundle ───────────────────────────────────────────────────────────────────────────────────────────
def published(w):
    """The bundle current.json holds, or None when nothing is published yet."""
    raw = w.get(B.CURRENT_URL)
    return None if raw is None else B.parse(raw.decode("utf-8"))


def release(w, create=False):
    """The `bundles` release (the API's object), or None; made when missing with `create`."""
    try:
        return w.gh(["api", f"repos/{REPO}/releases/tags/{TAG}"])
    except Fail as e:
        if "404" not in str(e) and "Not Found" not in str(e):
            raise
    if not create:
        return None
    log(f"making the release {TAG} (a pre-release, never the latest)")
    return w.gh(["api", "-X", "POST", f"repos/{REPO}/releases", "-f", f"tag_name={TAG}", "-f", "target_commitish=main",
                 "-f", f"name={RELEASE_NAME}", "-f", f"body={RELEASE_BODY}", "-F", "prerelease=true",
                 "-f", "make_latest=false"])


def assets(w, rel):
    """{name: asset} of release `rel`, every page."""
    out, page = {}, 1
    while True:
        got = w.gh(["api", f"repos/{REPO}/releases/{rel['id']}/assets?per_page=100&page={page}"]) or []
        for a in got:
            out[a["name"]] = a
        if len(got) < 100:
            return out
        page += 1


def upload(w, rel, path, name):
    """Uploads file `path` to release `rel` as `name`."""
    with tempfile.TemporaryDirectory() as d:
        p = pathlib.Path(d) / name
        shutil.copyfile(path, p)
        w.gh(["release", "upload", TAG, str(p), "--repo", REPO])


def publish_files(w, rel, ids, current):
    """Uploads bundle-<id>.json for each of `ids` the release lacks (refusing one there with other bytes), then makes
    current.json bundle `current`."""
    have = assets(w, rel)
    for bid in ids:
        name = f"bundle-{bid}.json"
        path = w.bundles / f"{bid}.json"
        if name in have:
            old = w.get(have[name]["browser_download_url"])
            if old is not None and old.replace(b"\r\n", b"\n") != path.read_bytes().replace(b"\r\n", b"\n"):
                raise Fail(f"{name} is already published with other bytes: a published bundle is never replaced")
            continue
        log(f"uploading {name}")
        upload(w, rel, path, name)
    have = assets(w, rel)
    tmp = f"current-{current}.json"
    if tmp in have:                               # left over from a run that stopped half way
        w.gh(["api", "-X", "DELETE", f"repos/{REPO}/releases/assets/{have[tmp]['id']}"])
    upload(w, rel, w.bundles / f"{current}.json", tmp)
    have = assets(w, rel)
    if "current.json" in have:
        w.gh(["api", "-X", "DELETE", f"repos/{REPO}/releases/assets/{have['current.json']['id']}"])
    w.gh(["api", "-X", "PATCH", f"repos/{REPO}/releases/assets/{have[tmp]['id']}", "-f", "name=current.json"])
    got = published(w)
    if got is None or got["id"] != current:
        raise Fail(f"current.json does not read back as {current} (it reads {got and got['id']})")
    log(f"published: current.json is bundle {current}")


# ── README ─────────────────────────────────────────────────────────────────────────────────────────────────────────
def readme_with(text, b):
    """README `text` with its "Supported versions" list replaced by bundle `b`'s summary_markdown()."""
    at = text.index(README_MARK)
    start = text.index("From bundle `", at)
    first = text.index("\n- ", start)
    end = text.index("\n\n", first)
    return text[:start] + B.summary_markdown(b) + text[end + 1:]


# ── issues ─────────────────────────────────────────────────────────────────────────────────────────────────────────
def open_issue(w):
    got = w.gh(["api", f"repos/{REPO}/issues?labels={LABEL}&state=open&per_page=10"]) or []
    return got[0] if got else None


def red(w, why, run_url=""):
    """Opens the one `follow-red` issue, or comments on it; the same `why` as its last word is not said again (an hourly
    schedule would otherwise comment every hour on one unresolved cause)."""
    mark = "<!-- follow-why " + hashlib.sha256(why.strip().encode("utf-8")).hexdigest()[:16] + " -->"
    body = (f"The follow workflow (docs/DECISIONS.md F27) published nothing: players keep the last good bundle.\n\n"
            f"{why}\n\n" + (f"Run: {run_url}\n\n" if run_url else "")
            + "This issue closes itself when a follow run publishes, or finds nothing to do.\n" + mark)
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
              "-f", "description=The follow workflow could not publish a bundle (F27)"])
    except Fail:
        pass                                      # the label is there already
    got = w.gh(["api", "-X", "POST", f"repos/{REPO}/issues", "-f", "title=follow: a bundle was not published",
                "-f", f"body={body}", "-f", f"labels[]={LABEL}"])
    log(f"opened issue #{got['number']}")
    return got["number"]


def green(w, what):
    issue = open_issue(w)
    if issue:
        w.gh(["api", "-X", "POST", f"repos/{REPO}/issues/{issue['number']}/comments", "-f", f"body={what}"])
        w.gh(["api", "-X", "PATCH", f"repos/{REPO}/issues/{issue['number']}", "-f", "state=closed"])
        log(f"closed issue #{issue['number']}")


# ── the steps ──────────────────────────────────────────────────────────────────────────────────────────────────────
def candidate(w, out=None):
    """-> {"kind", "bundle", "base", "published", "versions", "why"} (see the module's docstring)."""
    ids = B.local_ids(w.bundles)
    if not ids:
        raise Fail("no bundle committed in bundles/")
    base = ids[-1]
    pub = published(w)
    res = {"bundle": base, "base": base, "published": pub and pub["id"], "versions": [], "why": []}
    if pub is None:
        return dict(res, kind="unpublished", why=["nothing is published yet (no current.json on the release "
                                                  f"`{TAG}`): run the follow workflow once with publish_committed"])
    if not (w.bundles / f"{pub['id']}.json").is_file():
        raise Fail(f"the published bundle {pub['id']} is not in bundles/")
    pin = w.pin_main or load_tool("pin-bundle").main
    before = set(ids)
    if pin(["--out-dir", str(w.bundles), "--follow", base], log=lambda *a: log(*a)):
        raise Fail("pin-bundle --follow failed (its lines are above)")
    made = sorted(set(B.local_ids(w.bundles)) - before, key=B.id_key)
    cand = made[-1] if made else base
    res["bundle"] = cand
    if cand == pub["id"]:
        return dict(res, kind="none", why=["the published bundle is the newest, and nothing moved"])
    p = load_tool("pin-check").plan(B.load_local(cand, w.bundles), pub)
    res.update(kind=p["kind"], versions=p["versions"], why=p["why"])
    if p["kind"] == "none" and made:
        (w.bundles / f"{cand}.json").unlink()
        res["bundle"] = base
    if p["kind"] == "e2e":
        res["why"] = ([f"the newest committed bundle {base} changes how friends connect compared with the published "
                       f"{pub['id']}: run the end-to-end test (Actions > e2e, tier 1) for it, then publish it with "
                       "Actions > follow > Run workflow, publish_committed (F26, F27)"] + p["why"])
        if made:
            (w.bundles / f"{cand}.json").unlink()
            res["bundle"] = base
    if out and res["kind"] == "pins":
        pathlib.Path(out).mkdir(parents=True, exist_ok=True)
        shutil.copyfile(w.bundles / f"{res['bundle']}.json", pathlib.Path(out) / f"{res['bundle']}.json")
    return res


def publish(w, bid, file=None, base=None, run_url=""):
    dest = w.bundles / f"{bid}.json"
    new = not dest.is_file()
    if new:
        if not file:
            raise Fail(f"bundle {bid} is not in bundles/ and no --file was given")
        ids = B.local_ids(w.bundles)
        if base and ids and ids[-1] != base:
            raise Fail(f"main moved on (its newest bundle is {ids[-1]}, this run built on {base}): the next run follows")
        b = B.parse(pathlib.Path(file).read_text(encoding="utf-8"), bid)
        with open(dest, "w", encoding="utf-8", newline="\n") as f:
            f.write(B.dumps(b))
    b = B.load_local(bid, w.bundles)
    if B.local_ids(w.bundles)[-1] != bid:
        raise Fail(f"bundle {bid} is not the newest in bundles/: only the newest is published")
    if new:
        readme = w.root / "README.md"
        text = readme.read_text(encoding="utf-8")
        with open(readme, "w", encoding="utf-8", newline="\n") as f:
            f.write(readme_with(text, b))
        w.git(["add", f"bundles/{bid}.json", "README.md"], cwd=w.root)
        msg = (f"Bundle {bid}: follow Moddy and Moddy Worlds full releases (F27)\n\n"
               "Published by the follow workflow after the pin check passed" + (f": {run_url}" if run_url else ".") + "\n")
        w.git(["commit", "-m", msg], cwd=w.root)
        w.git(["push", "origin", "HEAD:main"], cwd=w.root)
        log(f"committed bundles/{bid}.json and README.md to main")
    rel = release(w, create=True)
    publish_files(w, rel, [bid], bid)
    green(w, f"Bundle {bid} is published" + (f" ({run_url})" if run_url else "") + ".")


def bootstrap(w, run_url=""):
    """Publishes every committed bundle the release lacks, and the newest as current.json (no new bundle is built)."""
    ids = B.local_ids(w.bundles)
    if not ids:
        raise Fail("no bundle committed in bundles/")
    for bid in ids:
        B.load_local(bid, w.bundles)                # every one validates before anything is uploaded
    rel = release(w, create=True)
    publish_files(w, rel, ids, ids[-1])
    green(w, f"Bundle {ids[-1]}, the newest committed, is published" + (f" ({run_url})" if run_url else "") + ".")


def keepalive(w):
    """GitHub disables a public repository's scheduled workflows after 60 days with no activity in it; enabling the
    workflow again (it is enabled: this changes nothing else) is activity that restarts that count."""
    w.gh(["api", "-X", "PUT", f"repos/{REPO}/actions/workflows/{WORKFLOW}/enable"])
    log(f"{WORKFLOW}: enabled (the 60-day count restarts)")


def outputs(res):
    """Writes the workflow's step outputs, when there is a GITHUB_OUTPUT."""
    path = os.environ.get("GITHUB_OUTPUT")
    if not path:
        return
    with open(path, "a", encoding="utf-8") as f:
        for k in ("kind", "bundle", "base", "published"):
            f.write(f"{k}={res.get(k) or ''}\n")
        f.write(f"versions={json.dumps(res['versions'])}\n")
        f.write("why<<FOLLOW_WHY\n" + "\n".join(res["why"]) + "\nFOLLOW_WHY\n")


def main(argv=None, w=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("candidate")
    c.add_argument("--out")
    p = sub.add_parser("publish")
    p.add_argument("--bundle", required=True)
    p.add_argument("--file")
    p.add_argument("--base")
    p.add_argument("--run-url", default="")
    s = sub.add_parser("bootstrap")
    s.add_argument("--run-url", default="")
    r = sub.add_parser("red")
    r.add_argument("--why", required=True)
    r.add_argument("--run-url", default="")
    g = sub.add_parser("green")
    g.add_argument("--why", required=True)
    sub.add_parser("keepalive")
    a = ap.parse_args(argv)
    w = w or World()
    try:
        if a.cmd == "candidate":
            res = candidate(w, a.out)
            print(json.dumps(res, sort_keys=True))
            for line in res["why"]:
                log(f"  {line}")
            outputs(res)
        elif a.cmd == "publish":
            publish(w, a.bundle, a.file, a.base, a.run_url)
        elif a.cmd == "bootstrap":
            bootstrap(w, a.run_url)
        elif a.cmd == "red":
            red(w, a.why, a.run_url)
        elif a.cmd == "green":
            green(w, a.why)
        else:
            keepalive(w)
    except (Fail, B.BadBundle, OSError, ValueError) as e:
        log(f"FAILED: {e}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
