"""tools/follow.py (F27): what the follow workflow decides and publishes, against a fake GitHub (`gh`), a fake download, over
a copy of the committed bundles. Follow never commits (main is protected): nothing here has a git to call."""
import importlib.util, io, json, os, pathlib, shutil, tempfile, unittest
from contextlib import redirect_stdout

import helpers
from moddy_friends import bundle as B

ROOT = helpers.ROOT


def load_tool(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), ROOT / "tools" / f"{name}.py")
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


F = load_tool("follow")
DL = "https://github.com/" + B.FRIENDS_REPO + "/releases/download/" + B.BUNDLES_TAG + "/"


class FakeGitHub:
    """The parts of GitHub follow.py uses: the `bundles` release and its assets, issues, labels, the workflow."""

    def __init__(self, release=True):
        self.release = {"id": 7, "tag_name": B.BUNDLES_TAG} if release else None
        self.assets = {}                                     # name -> {"id", "name", "bytes"}
        self.next_id = 100
        self.issues = []                                     # {"number", "state", "body", "comments": [bodies]}
        self.labels = set()
        self.calls = []
        self.created = None

    def add(self, name, data):
        self.next_id += 1
        self.assets[name] = {"id": self.next_id, "name": name, "bytes": data}

    def fields(self, args):
        out = {}
        for i, a in enumerate(args):
            if a in ("-f", "-F"):
                k, _, v = args[i + 1].partition("=")
                out[k] = v
        return out

    def __call__(self, args, data=None):
        self.calls.append(list(args))
        if args[:2] == ["release", "upload"]:
            p = pathlib.Path(args[3])
            if p.name in self.assets:
                raise F.Fail("gh release upload: asset exists")
            self.add(p.name, p.read_bytes())
            return None
        assert args[0] == "api", args
        method, rest = "GET", args[1:]
        if rest[0] == "-X":
            method, rest = rest[1], rest[2:]
        path, f = rest[0], self.fields(rest)
        repo = "repos/" + B.FRIENDS_REPO + "/"
        assert path.startswith(repo), path
        path = path[len(repo):]
        if path == "releases/tags/" + B.BUNDLES_TAG:
            if not self.release:
                raise F.Fail("gh api: HTTP 404: Not Found")
            return self.release
        if path == "releases" and method == "POST":
            self.created = f
            self.release = {"id": 8, "tag_name": f["tag_name"]}
            return self.release
        if path.startswith(f"releases/{self.release['id'] if self.release else 0}/assets"):
            page = int(path.split("&page=")[1])
            names = sorted(self.assets)[(page - 1) * 100:page * 100]
            return [{"id": self.assets[n]["id"], "name": n, "browser_download_url": DL + n} for n in names]
        if path.startswith("releases/assets/"):
            aid = int(path.split("/")[-1])
            name = next(n for n, a in self.assets.items() if a["id"] == aid)
            if method == "DELETE":
                del self.assets[name]
            elif method == "PATCH":
                a = self.assets.pop(name)
                self.assets[f["name"]] = dict(a, name=f["name"])
            return None
        if path.startswith("issues?"):
            return [dict(i, comments=len(i["comments"])) for i in self.issues if i["state"] == "open"]
        if path == "labels":
            if f["name"] in self.labels:
                raise F.Fail("gh api: HTTP 422: already_exists")
            self.labels.add(f["name"])
            return {}
        if path == "issues" and method == "POST":
            n = len(self.issues) + 1
            self.issues.append({"number": n, "state": "open", "body": f["body"], "title": f["title"], "comments": []})
            return {"number": n}
        if path.startswith("issues/"):
            parts = path.split("?")[0].split("/")
            issue = self.issues[int(parts[1]) - 1]
            if len(parts) == 3 and method == "POST":
                issue["comments"].append(f["body"])
                return {}
            if len(parts) == 3:
                return [{"body": b} for b in issue["comments"]]
            if method == "PATCH":
                issue["state"] = f["state"]
                return {}
        if path == "actions/workflows/follow.yml/enable" and method == "PUT":
            return None
        raise AssertionError(f"unexpected gh call {args}")

    def get(self, url):
        assert url.startswith(DL), url
        a = self.assets.get(url[len(DL):])
        return None if a is None else a["bytes"]


class Case(unittest.TestCase):
    def setUp(self):
        self.tmp = pathlib.Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        (self.tmp / "bundles").mkdir()
        shutil.copyfile(ROOT / "README.md", self.tmp / "README.md")

    def committed(self, *ids):
        for bid in ids:
            shutil.copyfile(ROOT / "bundles" / f"{bid}.json", self.tmp / "bundles" / f"{bid}.json")

    def world(self, gh, pin_main=None, get=None, sleep=None):
        return F.World(gh=gh, get=get or gh.get, root=self.tmp, pin_main=pin_main or (lambda argv, log=None: 0),
                       sleep=sleep or (lambda s: None))

    def publish_current(self, gh, bid):
        gh.add(f"bundle-{bid}.json", (ROOT / "bundles" / f"{bid}.json").read_bytes())
        gh.add("current.json", (ROOT / "bundles" / f"{bid}.json").read_bytes())

    def quiet(self, fn, *a, **kw):
        with redirect_stdout(io.StringIO()):
            return fn(*a, **kw)

    def pin_makes(self, src, bid):
        """A fake `pin-bundle --follow` that writes bundle `src`'s contents as the new bundle `bid`."""
        def pin_main(argv, log=None):
            self.assertEqual(argv[argv.index("--follow") + 1], B.local_ids(self.tmp / "bundles")[-1])
            b = B.load_local(src, ROOT / "bundles")
            b["id"] = bid
            (self.tmp / "bundles" / f"{bid}.json").write_text(B.dumps(b), encoding="utf-8")
            return 0
        return pin_main


class Candidate(Case):
    def test_nothing_published_yet_says_to_bootstrap(self):
        self.committed("2026-12-05.4")
        res = self.quiet(F.candidate, self.world(FakeGitHub()))
        self.assertEqual(res["kind"], "unpublished")
        self.assertIn("publish_committed", res["why"][0])

    def test_nothing_moved_is_none_and_leaves_nothing_behind(self):
        self.committed("2026-12-05.3", "2026-12-05.4")
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.4")
        res = self.quiet(F.candidate, self.world(gh))
        self.assertEqual((res["kind"], res["bundle"]), ("none", "2026-12-05.4"))
        self.assertEqual(B.local_ids(self.tmp / "bundles"), ["2026-12-05.3", "2026-12-05.4"])

    def test_a_candidate_that_moves_nothing_a_player_installs_is_removed(self):
        self.committed("2026-12-05.1", "2026-12-05.2")              # 05.1 -> 05.2 plans "none"
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.1")
        os.remove(self.tmp / "bundles" / "2026-12-05.2.json")
        res = self.quiet(F.candidate, self.world(gh, self.pin_makes("2026-12-05.2", "2026-12-06.1")))
        self.assertEqual((res["kind"], res["bundle"]), ("none", "2026-12-05.1"))
        self.assertEqual(B.local_ids(self.tmp / "bundles"), ["2026-12-05.1"])

    def test_moved_pins_are_a_pin_check_and_the_candidate_goes_to_out(self):
        self.committed("2026-12-05.3")                               # 05.3 -> 05.4 plans "pins"
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.3")
        out = self.tmp / "out"
        res = self.quiet(F.candidate, self.world(gh, self.pin_makes("2026-12-05.4", "2026-12-06.1")), out)
        self.assertEqual((res["kind"], res["bundle"], res["base"], res["published"]),
                         ("pins", "2026-12-06.1", "2026-12-05.3", "2026-12-05.3"))
        self.assertTrue(res["versions"])
        self.assertTrue((out / "2026-12-06.1.json").is_file())

    def test_a_committed_bundle_not_yet_published_that_moves_only_pins_is_checked_too(self):
        self.committed("2026-12-05.3", "2026-12-05.4")
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.3")
        res = self.quiet(F.candidate, self.world(gh), self.tmp / "out")
        self.assertEqual((res["kind"], res["bundle"]), ("pins", "2026-12-05.4"))

    def test_a_committed_bundle_that_changes_how_friends_connect_waits_for_a_person(self):
        self.committed("2026-12-05.2", "2026-12-05.4")               # 05.2 -> 05.4 plans "e2e"
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.2")
        res = self.quiet(F.candidate, self.world(gh, self.pin_makes("2026-12-05.4", "2026-12-06.1")), self.tmp / "o")
        self.assertEqual((res["kind"], res["bundle"]), ("e2e", "2026-12-05.4"))
        self.assertIn("end-to-end", res["why"][0])
        self.assertEqual(B.local_ids(self.tmp / "bundles"), ["2026-12-05.2", "2026-12-05.4"])
        self.assertFalse((self.tmp / "o").exists())

    def test_outputs_for_the_workflow(self):
        out = self.tmp / "gh_out"
        os.environ["GITHUB_OUTPUT"] = str(out)
        self.addCleanup(os.environ.pop, "GITHUB_OUTPUT", None)
        F.outputs({"kind": "pins", "bundle": "a", "base": "b", "published": None, "versions": ["1.21.8"],
                   "why": ["one", "two"]})
        self.assertEqual(out.read_text(encoding="utf-8"),
                         'kind=pins\nbundle=a\nbase=b\npublished=\nversions=["1.21.8"]\n'
                         "why<<FOLLOW_WHY\none\ntwo\nFOLLOW_WHY\n")


class Publish(Case):
    def new_bundle(self, src, bid):
        b = B.load_local(src, ROOT / "bundles")
        b["id"] = bid
        p = self.tmp / "art" / f"{bid}.json"
        p.parent.mkdir()
        p.write_text(B.dumps(b), encoding="utf-8")
        return p

    def test_a_new_bundle_is_published_to_the_release_and_nothing_is_committed(self):
        self.committed("2026-12-05.3")
        readme = (self.tmp / "README.md").read_text(encoding="utf-8")
        gh = FakeGitHub(release=False)
        f = self.new_bundle("2026-12-05.4", "2026-12-06.1")
        self.quiet(F.publish, self.world(gh), "2026-12-06.1", str(f), "2026-12-05.3", "https://run")
        self.assertEqual((self.tmp / "README.md").read_text(encoding="utf-8"), readme)
        self.assertEqual((gh.created["prerelease"], gh.created["make_latest"]), ("true", "false"))
        self.assertEqual(sorted(gh.assets), ["bundle-2026-12-06.1.json", "current.json"])
        self.assertEqual(json.loads(gh.assets["current.json"]["bytes"])["id"], "2026-12-06.1")

    def test_the_next_follow_builds_on_a_published_bundle_that_was_never_committed(self):
        self.committed("2026-12-05.3")
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.3")
        f = self.new_bundle("2026-12-05.4", "2026-12-06.1")
        self.quiet(F.publish, self.world(gh), "2026-12-06.1", str(f), "2026-12-05.3")
        self.setUp()                                     # the next run: a fresh checkout of main, which lacks 06.1
        self.committed("2026-12-05.3")
        res = self.quiet(F.candidate, self.world(gh, self.pin_makes("2026-12-05.4", "2026-12-06.2")))
        self.assertEqual((res["base"], res["published"]), ("2026-12-06.1", "2026-12-06.1"))
        self.assertEqual((self.tmp / "bundles" / "2026-12-06.1.json").read_bytes(),
                         gh.assets["bundle-2026-12-06.1.json"]["bytes"])
        self.assertEqual((res["kind"], res["bundle"]), ("none", "2026-12-06.1"))   # 06.2 moves nothing past 06.1
        self.setUp()                                     # publishing in a fresh checkout too
        self.committed("2026-12-05.3")
        f = self.new_bundle("2026-12-05.4", "2026-12-06.2")
        self.quiet(F.publish, self.world(gh), "2026-12-06.2", str(f), "2026-12-06.1")
        self.assertEqual(json.loads(gh.assets["current.json"]["bytes"])["id"], "2026-12-06.2")

    def test_a_published_bundle_newer_than_this_run_s_is_never_replaced_by_it(self):
        self.committed("2026-12-05.3")
        gh = FakeGitHub()
        gh.add("bundle-2026-12-06.1.json", (ROOT / "bundles" / "2026-12-05.4.json").read_bytes().replace(
            b'"2026-12-05.4"', b'"2026-12-06.1"'))
        gh.add("current.json", gh.assets["bundle-2026-12-06.1.json"]["bytes"])
        f = self.new_bundle("2026-12-05.4", "2026-12-05.9")
        with self.assertRaisesRegex(F.Fail, "moved on"):
            self.quiet(F.publish, self.world(gh), "2026-12-05.9", str(f), "2026-12-05.3")
        self.assertEqual(json.loads(gh.assets["current.json"]["bytes"])["id"], "2026-12-06.1")

    def test_a_committed_bundle_is_published_with_nothing_to_commit_and_the_old_ones_stay(self):
        self.committed("2026-12-05.3", "2026-12-05.4")
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.3")
        gh.add("current-2026-12-05.4.json", b"left over from a run that stopped")
        self.quiet(F.publish, self.world(gh), "2026-12-05.4")
        self.assertEqual(sorted(gh.assets), ["bundle-2026-12-05.3.json", "bundle-2026-12-05.4.json", "current.json"])
        self.assertEqual(json.loads(gh.assets["current.json"]["bytes"])["id"], "2026-12-05.4")
        uploads = [c for c in gh.calls if c[:2] == ["release", "upload"]]
        self.assertEqual([pathlib.Path(c[3]).name for c in uploads],
                         ["bundle-2026-12-05.4.json", "current-2026-12-05.4.json"])

    def test_a_published_bundle_is_never_replaced(self):
        self.committed("2026-12-05.4")
        gh = FakeGitHub()
        gh.add("bundle-2026-12-05.4.json", b'{"other": "bytes"}')
        with self.assertRaisesRegex(F.Fail, "never replaced"):
            self.quiet(F.publish, self.world(gh), "2026-12-05.4")
        self.assertNotIn("current.json", gh.assets)

    def test_only_the_newest_is_published(self):
        self.committed("2026-12-05.3", "2026-12-05.4")
        with self.assertRaisesRegex(F.Fail, "not the newest"):
            self.quiet(F.publish, self.world(FakeGitHub()), "2026-12-05.3")

    def test_a_stale_cached_current_json_is_waited_out_not_failed(self):
        self.committed("2026-12-05.3", "2026-12-05.4")
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.3")
        old = gh.assets["current.json"]["bytes"]
        stale = {"left": 3}

        def cached_get(url):                 # the download cache keeps the old current.json for three reads
            if url.endswith("/current.json") and stale["left"] and gh.assets["current.json"]["bytes"] != old:
                stale["left"] -= 1
                return old
            return gh.get(url)
        waits = []
        w = self.world(gh, get=cached_get, sleep=waits.append)
        self.quiet(F.publish, w, "2026-12-05.4")
        self.assertEqual(F.published(F.World(gh=gh, get=gh.get, root=self.tmp))["id"], "2026-12-05.4")
        self.assertEqual(len(waits), 3)

    def test_a_current_json_that_never_reads_back_fails_after_the_last_try(self):
        self.committed("2026-12-05.3", "2026-12-05.4")
        gh = FakeGitHub()
        self.publish_current(gh, "2026-12-05.3")
        old = gh.assets["current.json"]["bytes"]
        waits = []
        w = self.world(gh, get=lambda url: old if url.endswith("/current.json") else gh.get(url), sleep=waits.append)
        with self.assertRaises(F.Fail):
            self.quiet(F.publish, w, "2026-12-05.4")
        self.assertEqual(len(waits), F.READBACK_TRIES - 1)

    def test_publishing_closes_the_red_issue(self):
        self.committed("2026-12-05.4")
        gh = FakeGitHub()
        w = self.world(gh)
        self.quiet(F.red, w, "the pin check failed", "https://run/1")
        self.quiet(F.publish, w, "2026-12-05.4")
        self.assertEqual(gh.issues[0]["state"], "closed")


class Bootstrap(Case):
    def test_every_committed_bundle_is_uploaded_and_the_newest_is_current(self):
        ids = B.local_ids(ROOT / "bundles")
        self.committed(*ids)
        gh = FakeGitHub(release=False)
        self.assertEqual(self.quiet(F.main, ["bootstrap", "--run-url", "https://run"], w=self.world(gh)), 0)
        self.assertEqual(sorted(gh.assets), sorted([f"bundle-{i}.json" for i in ids] + ["current.json"]))
        self.assertEqual(json.loads(gh.assets["current.json"]["bytes"])["id"], ids[-1])
        for i in ids:
            self.assertEqual(gh.assets[f"bundle-{i}.json"]["bytes"], (ROOT / "bundles" / f"{i}.json").read_bytes())
        before = len([c for c in gh.calls if c[:2] == ["release", "upload"]])
        self.assertEqual(self.quiet(F.main, ["bootstrap"], w=self.world(gh)), 0)         # again: only current.json moves
        self.assertEqual(len([c for c in gh.calls if c[:2] == ["release", "upload"]]), before + 1)

    def test_a_published_bundle_newer_than_every_committed_one_is_not_taken_back(self):
        self.committed("2026-12-05.4")
        gh = FakeGitHub()
        gh.add("bundle-2026-12-06.1.json", (ROOT / "bundles" / "2026-12-05.4.json").read_bytes().replace(
            b'"2026-12-05.4"', b'"2026-12-06.1"'))
        gh.add("current.json", gh.assets["bundle-2026-12-06.1.json"]["bytes"])
        self.assertEqual(self.quiet(F.main, ["bootstrap"], w=self.world(gh)), 1)
        self.assertEqual(json.loads(gh.assets["current.json"]["bytes"])["id"], "2026-12-06.1")

    def test_a_bad_committed_bundle_uploads_nothing(self):
        self.committed("2026-12-05.4")
        (self.tmp / "bundles" / "2026-12-06.1.json").write_text('{"schema": 1}', encoding="utf-8")
        gh = FakeGitHub()
        self.assertEqual(self.quiet(F.main, ["bootstrap"], w=self.world(gh)), 1)
        self.assertEqual(gh.assets, {})


class Red(Case):
    def test_one_issue_opened_updated_and_not_repeated(self):
        gh = FakeGitHub()
        w = self.world(gh)
        self.assertEqual(self.quiet(F.red, w, "the pin check failed on 1.21.8", "https://run/1"), 1)
        self.assertEqual(gh.labels, {F.LABEL})
        self.assertIn("the pin check failed on 1.21.8", gh.issues[0]["body"])
        self.assertIn("https://run/1", gh.issues[0]["body"])
        self.quiet(F.red, w, "the pin check failed on 1.21.8", "https://run/2")   # the same cause: said once
        self.assertEqual(gh.issues[0]["comments"], [])
        self.quiet(F.red, w, "a new reason", "https://run/3")
        self.quiet(F.red, w, "a new reason", "https://run/4")
        self.assertEqual(len(gh.issues), 1)
        self.assertEqual(len(gh.issues[0]["comments"]), 1)
        self.quiet(F.red, w, "the pin check failed on 1.21.8")                # back to the first: said again
        self.assertEqual(len(gh.issues[0]["comments"]), 2)

    def test_green_closes_it(self):
        gh = FakeGitHub()
        w = self.world(gh)
        self.quiet(F.red, w, "why")
        self.assertEqual(self.quiet(F.main, ["green", "--why", "nothing moved"], w=w), 0)
        self.assertEqual((gh.issues[0]["state"], gh.issues[0]["comments"]), ("closed", ["nothing moved"]))

    def test_green_with_no_issue_does_nothing(self):
        gh = FakeGitHub()
        F.green(self.world(gh), "fine")
        self.assertFalse([c for c in gh.calls if "-X" in c])


class Misc(Case):
    def test_keepalive_enables_the_workflow(self):
        gh = FakeGitHub()
        self.assertEqual(self.quiet(F.main, ["keepalive"], w=self.world(gh)), 0)
        self.assertEqual(gh.calls, [["api", "-X", "PUT", f"repos/{B.FRIENDS_REPO}/actions/workflows/follow.yml/enable"]])

    def test_the_workflow_runs_this_tool_and_the_pin_check(self):
        y = (ROOT / ".github" / "workflows" / "follow.yml").read_text(encoding="utf-8")
        for s in ("tools/follow.py candidate", "tools/follow.py publish", "tools/follow.py bootstrap",
                  "tools/follow.py red", "tools/follow.py green", "tools/follow.py keepalive", "./.github/workflows/pin-check.yml",
                  "publish_committed", "schedule:"):
            self.assertIn(s, y)
        p = (ROOT / ".github" / "workflows" / "pin-check.yml").read_text(encoding="utf-8")
        self.assertIn("workflow_call:", p)


if __name__ == "__main__":
    unittest.main()
