"""tools/release-check.py (F28): the install judge over a made-up Minecraft folder, promote and the release-red issue
against a fake GitHub (`gh`) and a fake git."""
import hashlib, io, json, pathlib, tempfile, unittest
from contextlib import redirect_stdout

import helpers
from moddy_friends import bundle as B
from test_follow import load_tool

RC = load_tool("release-check")
REPO = "repos/" + B.FRIENDS_REPO + "/"
RUN = "https://github.com/" + B.FRIENDS_REPO + "/actions/runs/123"


class FakeGitHub:
    def __init__(self, pre=True):
        self.rel = {"id": 9, "tag_name": "v1.2.3", "prerelease": pre, "body": "notes", "html_url": "https://x/v1.2.3"}
        self.issues = []
        self.calls = []

    def __call__(self, args, data=None):
        self.calls.append(list(args))
        assert args[0] == "api", args
        method, rest = "GET", args[1:]
        if rest[0] == "-X":
            method, rest = rest[1], rest[2:]
        path = rest[0]
        assert path.startswith(REPO), path
        path = path[len(REPO):]
        f = {}
        for i, x in enumerate(rest):
            if x in ("-f", "-F"):
                k, _, v = rest[i + 1].partition("=")
                f[k] = v
        if path == "releases/tags/v1.2.3":
            return dict(self.rel)
        if path.startswith("releases/tags/"):
            raise RC.Fail("gh api: HTTP 404")
        if path == "releases/9" and method == "PATCH":
            self.rel["prerelease"] = f["prerelease"] != "false"
            self.rel["body"] = f["body"]
            self.patch = f
            return dict(self.rel)
        if path.startswith("issues?labels="):
            return [i for i in self.issues if i["state"] == "open"]
        if path == "labels":
            return {}
        if path == "issues" and method == "POST":
            i = {"number": len(self.issues) + 1, "state": "open", "body": f["body"], "comments": 0, "c": []}
            self.issues.append(i)
            return i
        n = int(path.split("/")[1])
        i = self.issues[n - 1]
        if path.endswith("/comments") and method == "POST":
            i["c"].append(f["body"])
            i["comments"] = len(i["c"])
            return {}
        if "/comments?" in path:
            return [{"body": b} for b in i["c"]]
        if method == "PATCH":
            i["state"] = f["state"]
            return i
        raise AssertionError(path)


def world(gh, main=("refs/tags/v1.2.3^{commit}", "abc")):
    return RC.World(gh=gh, on_main=lambda ref: ref in main, today=lambda: "2026-12-05")


def quiet(fn, *a, **k):
    with redirect_stdout(io.StringIO()):
        return fn(*a, **k)


class Promote(unittest.TestCase):
    def test_the_release_check_promotes_with_its_run(self):
        g = FakeGitHub()
        quiet(RC.promote, world(g), "v1.2.3", check_run=RUN, from_sha="abc")
        self.assertFalse(g.rel["prerelease"])
        self.assertEqual(g.patch["make_latest"], "true")
        self.assertTrue(g.rel["body"].startswith("notes\n\n"))
        self.assertIn("signed off by the release check (" + RUN + ")", g.rel["body"])

    def test_a_person_promotes(self):
        g = FakeGitHub()
        quiet(RC.promote, world(g), "v1.2.3", played_by="someone")
        self.assertIn("Promoted to a full release on 2026-12-05, signed off by @someone.", g.rel["body"])

    def test_never_from_a_branch(self):
        g = FakeGitHub()
        with self.assertRaises(RC.Fail):
            quiet(RC.promote, world(g), "v1.2.3", check_run=RUN, from_sha="branch-sha")
        self.assertTrue(g.rel["prerelease"])

    def test_refusals(self):
        for kw in ({"played_by": "bad login!"}, {"played_by": "a", "check_run": RUN, "from_sha": "abc"}, {},
                   {"check_run": "https://example.com/runs/1", "from_sha": "abc"}):
            g = FakeGitHub()
            with self.assertRaises(RC.Fail, msg=kw):
                quiet(RC.promote, world(g), "v1.2.3", **kw)
            self.assertTrue(g.rel["prerelease"])
        with self.assertRaises(RC.Fail):
            quiet(RC.promote, world(FakeGitHub()), "1.2.3", played_by="a")
        with self.assertRaises(RC.Fail):                     # the tag is not on main
            quiet(RC.promote, world(FakeGitHub(), main=("abc",)), "v1.2.3", check_run=RUN, from_sha="abc")
        with self.assertRaises(RC.Fail):                     # a full release already
            quiet(RC.promote, world(FakeGitHub(pre=False)), "v1.2.3", played_by="a")


class Issue(unittest.TestCase):
    def test_red_opens_once_then_green_closes(self):
        g = FakeGitHub()
        w = world(g)
        quiet(RC.red, w, "v1.2.3", "the desktop job failed", RUN)
        quiet(RC.red, w, "v1.2.3", "the desktop job failed", RUN)           # the same cause: not said twice
        self.assertEqual(len(g.issues), 1)
        self.assertEqual(g.issues[0]["c"], [])
        quiet(RC.red, w, "v1.2.4", "the install failed", RUN)
        self.assertEqual(len(g.issues[0]["c"]), 1)
        quiet(RC.green, w, "v1.2.5", RUN)
        self.assertEqual(g.issues[0]["state"], "closed")
        quiet(RC.green, w, "v1.2.5", RUN)                                    # nothing open: nothing to do
        self.assertEqual(len(g.issues), 1)


class Fetch(unittest.TestCase):
    def files(self):
        f = {n: n.encode("utf-8") * 3 for n in RC.FILES}
        sums = "".join(f"{hashlib.sha256(v).hexdigest()}  {n}\n" for n, v in sorted(f.items()))
        f["SHA256SUMS"] = sums.encode("utf-8")
        return f

    def world(self, files):
        base = RC.download_url("v1.2.3") + "/"
        return RC.World(gh=None, on_main=None, get=lambda url: files[url[len(base):]])

    def test_every_file_checked(self):
        with tempfile.TemporaryDirectory() as td:
            got = quiet(RC.fetch, self.world(self.files()), "v1.2.3", td)
            self.assertEqual(sorted(got), sorted(RC.FILES))
            self.assertEqual((pathlib.Path(td) / "install.sh").read_bytes(), b"install.sh" * 3)

    def test_a_changed_file_or_a_missing_one_fails(self):
        f = self.files()
        f["install.sh"] = b"something else"
        with tempfile.TemporaryDirectory() as td, self.assertRaises(RC.Fail):
            quiet(RC.fetch, self.world(f), "v1.2.3", td)
        f = self.files()
        f["SHA256SUMS"] = b"".join(l + b"\n" for l in f["SHA256SUMS"].splitlines() if not l.endswith(b"install.ps1"))
        with tempfile.TemporaryDirectory() as td, self.assertRaises(RC.Fail):
            quiet(RC.fetch, self.world(f), "v1.2.3", td)


class Install(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.mc = pathlib.Path(self._td.name).resolve() / "minecraft"
        self.b = json.loads((helpers.ROOT / "bundles" / (B.local_ids()[-1] + ".json")).read_text(encoding="utf-8"))
        self.v = sorted(B.solo_versions(self.b))[0]
        e = B.solo_versions(self.b)[self.v]
        self.vid = "neoforge-" + e["neoforge"]
        game = self.mc / "instances" / ("moddy-solo-" + self.v)
        (game / "mods").mkdir(parents=True)
        self.jar = game / "mods" / e["moddy"]["asset"]
        self.jar.write_bytes(b"a stand-in Moddy")
        self.b["solo"][self.v]["moddy"]["sha256"] = hashlib.sha256(b"a stand-in Moddy").hexdigest()
        (self.mc / "versions" / self.vid).mkdir(parents=True)
        (self.mc / "versions" / self.vid / (self.vid + ".json")).write_text("{}", encoding="utf-8")
        prof = {"profiles": {"moddy-solo-" + self.v: {"name": "Moddy", "lastVersionId": self.vid, "gameDir": str(game)}}}
        (self.mc / "launcher_profiles.json").write_text(json.dumps(prof), encoding="utf-8")

    def tearDown(self):
        self._td.cleanup()

    def test_a_whole_install_passes(self):
        self.assertEqual(RC.verify_install(self.mc, self.v, self.b), [])

    def test_a_changed_jar_fails(self):
        self.jar.write_bytes(b"something else")
        self.assertEqual(len(RC.verify_install(self.mc, self.v, self.b)), 1)

    def test_no_neoforge_no_profile(self):
        (self.mc / "versions" / self.vid / (self.vid + ".json")).unlink()
        (self.mc / "launcher_profiles.json").write_text('{"profiles": {}}', encoding="utf-8")
        self.assertEqual(len(RC.verify_install(self.mc, self.v, self.b)), 2)

    def test_the_bundle_the_state_file_names(self):
        st = self.mc / "instances" / ("moddy-solo-" + self.v) / ".moddy-friends.json"
        st.write_text(json.dumps({"role": "solo", "bundle": self.b["id"]}), encoding="utf-8")
        urls = []
        w = RC.World(gh=None, on_main=None, get=lambda u: urls.append(u) or json.dumps(self.b).encode("utf-8"))
        self.assertEqual(RC.installed_bundle(w, self.mc, self.v)["id"], self.b["id"])
        self.assertEqual(urls, [B.DOWNLOADS + "bundle-" + self.b["id"] + ".json"])
        st.write_text(json.dumps({"bundle": "../x"}), encoding="utf-8")
        with self.assertRaises(RC.Fail):
            RC.installed_bundle(w, self.mc, self.v)

    def test_a_version_without_just_moddy(self):
        self.assertEqual(len(RC.verify_install(self.mc, "1.2.3", self.b)), 1)


if __name__ == "__main__":
    unittest.main()
