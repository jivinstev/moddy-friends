"""A mod from this repository's own GitHub releases (Moddy Friends) in an interim bundle (F21): the schema, and host,
join, repair, re-run and uninstall installing it like any other pinned jar (java/test/.../GithubModTest.java is the
same, for the Java installer)."""
import copy, hashlib, json, re, unittest

import helpers
from moddy_friends import bundle as B, core, state as S

URL = (f"https://github.com/{B.FRIENDS_REPO}/releases/download/moddyfriends-0.1.0-mc1.21.8/"
       "moddyfriends-0.1.0%2Bmc1.21.8.jar")
NAME = "moddyfriends-0.1.0+mc1.21.8.jar"


class Schema(helpers.Case):
    def setUp(self):
        super().setUp()
        self.w.make_interim()

    def bad(self, change, words):
        b = copy.deepcopy(self.w.bundle)
        change(b)
        with self.assertRaises(B.BadBundle) as c:
            B.validate(b)
        self.assertIn(words, str(c.exception))

    def test_the_interim_fixture_validates(self):
        B.validate(copy.deepcopy(self.w.bundle))
        self.assertEqual(B.enabled_mods(self.w.bundle), ["automodpack", "e4all", "moddyfriends", "voicechat"])
        self.assertEqual(B.summarize(self.w.bundle)["unsupported"]["Moddy Friends is not released for this version yet"],
                         ["1.21.1", "26.3"])

    def test_refusals(self):
        pin = lambda b: b["versions"]["1.21.8"]["mods"]["moddyfriends"]
        self.bad(lambda b: b.pop("interim"), "not an interim one")
        self.bad(lambda b: b.update(interim="<b>see</b>\nhere"), "interim: the reason")
        self.bad(lambda b: b.update(interim=True), "not an interim one")
        self.bad(lambda b: pin(b).update(prerelease="yes"), "prerelease is not true/false")
        self.bad(lambda b: pin(b).update(prerelease=1), "prerelease is not true/false")
        self.bad(lambda b: pin(b).pop("tag"), "no tag")
        self.bad(lambda b: pin(b).update(url=URL.replace(B.FRIENDS_REPO, B.TRUSTED_REPOS[0])), "release asset of")
        self.bad(lambda b: pin(b).update(url=helpers.mr_url(1, NAME)), "release asset of")
        self.bad(lambda b: pin(b).update(filename="other.jar"), "tag and filename")
        self.bad(lambda b: pin(b).update(version_number="0.2.0"), "the tag is not moddyfriends-<version_number>-mc1.21.8")
        self.bad(lambda b: pin(b).update(sha512="ab"), "sha512")
        self.bad(lambda b: pin(b).update(size=True), "no size")
        self.bad(lambda b: b["versions"]["1.21.8"]["mods"].pop("moddyfriends"), "no pin for moddyfriends")
        self.bad(lambda b: b["mods"]["moddyfriends"].update(github="someone/else"), "this installer's repository")

    def test_a_full_release_needs_no_interim(self):
        b = copy.deepcopy(self.w.bundle)
        b["versions"]["1.21.8"]["mods"]["moddyfriends"]["prerelease"] = False
        b.pop("interim")
        B.validate(b)


class Install(helpers.Case):
    def setUp(self):
        super().setUp()
        self.w.make_interim()
        self.cf = self.tmp / "curseforge"
        self.cf.mkdir()
        self.roots = [("CurseForge", self.cf)]
        self.lp = self.mc / "launcher_profiles.json"
        self.lp.write_text(json.dumps({"profiles": {}, "settings": {}, "version": 3}), encoding="utf-8")

    def host(self, d, *extra):
        return self.run_cli(["host", "--instance", str(d), "--name", "exampleplayer", "--yes"] + list(extra),
                            roots=self.roots)

    def entry(self, d):
        return next(f for f in S.read(d)["files"] if f["key"] == "moddyfriends")

    def test_host_installs_it_checks_it_records_it_repairs_and_uninstalls_it(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.assertEqual(self.host(d), 0)
        self.assertEqual((d / "mods" / NAME).read_bytes(), self.w.friends_jar[1])
        self.assertIn(URL, self.w.calls)
        self.assertIn("NOTE: Moddy Friends 0.1.0 is a pre-release: bundle 2026-12-02.1 is an interim one "
                      "(Moddy Friends 0.1.0 for 1.21.8 is a pre-release (F21)).", self.out())
        e = self.entry(d)
        self.assertEqual((e["name"], e["url"], e["sha512"], e["ours"]),
                         (NAME, URL, hashlib.sha512(self.w.friends_jar[1]).hexdigest(), True))
        (d / "mods" / NAME).write_bytes(b"broken")
        self.log.clear()
        self.assertEqual(self.run_cli(["repair", "--instance", str(d), "--yes"], roots=self.roots), 0)
        self.assertIn(f"1 file(s) missing or changed: {NAME}", self.out())
        self.assertEqual((d / "mods" / NAME).read_bytes(), self.w.friends_jar[1])
        self.assertEqual(self.run_cli(["uninstall", "--instance", str(d), "--yes"], roots=self.roots), 0)
        self.assertFalse((d / "mods" / NAME).exists())
        self.assertTrue((d / core.REMOVED / NAME).is_file())

    def test_a_jar_that_does_not_match_its_sha512_writes_nothing(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.w.blobs[URL] = helpers.jar("moddyfriends", "# tampered")
        with self.assertRaisesRegex(core.Refuse, re.escape(f"{NAME}: its sha512 does not match")):
            self.host(d)
        self.assertEqual(list((d / "mods").iterdir()), [])

    def test_a_rerun_moves_the_host_to_the_bundles_version(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.assertEqual(self.host(d), 0)
        b = self.w.bundle                               # the bundle moves to 0.1.1 (a full release)
        data = helpers.jar("moddyfriends", "# 0.1.1")
        tag, name = "moddyfriends-0.1.1-mc1.21.8", "moddyfriends-0.1.1+mc1.21.8.jar"
        url = f"https://github.com/{B.FRIENDS_REPO}/releases/download/{tag}/moddyfriends-0.1.1%2Bmc1.21.8.jar"
        self.w.blobs[url] = data
        b["versions"]["1.21.8"]["mods"]["moddyfriends"] = {"tag": tag, "version_number": "0.1.1", "filename": name,
                                                          "url": url, "size": len(data), "prerelease": False,
                                                          "sha512": hashlib.sha512(data).hexdigest()}
        b.pop("interim")
        (self.w.bundle_dir / f"{b['id']}.json").write_text(B.dumps(B.validate(b)), encoding="utf-8")
        self.log.clear()
        self.assertEqual(self.host(d), 0)
        self.assertNotIn("pre-release", self.out())
        self.assertTrue((d / "mods" / name).is_file())
        self.assertFalse((d / "mods" / NAME).exists())
        self.assertTrue((d / core.REPLACED / NAME).is_file())   # place() moves an older jar of the same mod id
        self.assertEqual(self.entry(d)["url"], url)
        self.assertEqual(S.read(d)["replaced"], [])             # ... and it was ours: not put back by uninstall

    def test_join_installs_it_and_a_rerun_repairs_it(self):
        code = self.code(moddy="1.0.9")
        game = lambda net, plat, mcdir, mc, neo, dry, log: f"neoforge-{neo}"
        self.assertEqual(self.run_cli(["join", code, "--yes", "--minecraft-dir", str(self.mc)], game=game), 0)
        g = self.mc / "instances" / "moddy-friends-exampleplayer-1.21.8"
        self.assertEqual((g / "mods" / NAME).read_bytes(), self.w.friends_jar[1])
        self.assertIn("NOTE: Moddy Friends 0.1.0 is a pre-release", self.out())
        self.assertEqual(self.entry(g)["url"], URL)
        (g / "mods" / NAME).unlink()
        self.assertEqual(self.run_cli(["join", code, "--yes", "--minecraft-dir", str(self.mc)], game=game), 0)
        self.assertTrue((g / "mods" / NAME).is_file())

    def test_hosting_an_unsupported_version_says_why(self):
        d = helpers.curseforge(self.cf, "Old", "1.21.1", "21.1.268")
        with self.assertRaisesRegex(core.Refuse, "Moddy Friends is not released for this version yet"):
            self.host(d)


if __name__ == "__main__":
    unittest.main()
