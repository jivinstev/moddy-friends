"""join, repair and uninstall: a guest profile in a fake .minecraft, with the NeoForge step faked (no real downloads)."""
import json, unittest

import helpers
from helpers import UUID
from moddy_friends import configs as C, core, state as S


class Guest(helpers.Case):
    def setUp(self):
        super().setUp()
        self.game_calls = []
        self.lp = self.mc / "launcher_profiles.json"
        self.lp.write_text(json.dumps({"profiles": {"mine": {"name": "Mine", "lastVersionId": "1.21.8", "type": "custom"}},
                                       "settings": {"x": 1}, "version": 3}, indent=2), encoding="utf-8")

    def game(self, net, plat, mcdir, mc, neo, dry, log):
        self.game_calls.append((str(mcdir), mc, neo, dry))
        return f"neoforge-{neo}"

    def join(self, code, *extra):
        return self.run_cli(["join", code, "--yes", "--minecraft-dir", str(self.mc)] + list(extra), game=self.game)

    def dir(self, mc="1.21.8"):
        return self.mc / "instances" / f"moddy-friends-exampleplayer-{mc}"

    def test_join_makes_a_new_profile_with_the_hosts_set(self):
        self.assertEqual(self.join(self.code(worlds=["isle"])), 0)
        d = self.dir()
        names = sorted(p.name for p in (d / "mods").iterdir())
        self.assertEqual(names, ["automodpack-1.21.8.jar", "e4all-1.21.8.jar", "moddingfromamod-1.0.9+mc1.21.8.jar",
                                 "moddyisle-0.1.7+mc1.21.8.jar", "voicechat-1.21.8.jar"])
        self.assertEqual(self.game_calls, [(str(self.mc), "1.21.8", "21.8.57", False)])
        lp = json.loads(self.lp.read_text(encoding="utf-8"))
        p = lp["profiles"]["moddy-friends-exampleplayer-1.21.8"]
        self.assertEqual((p["name"], p["lastVersionId"], p["gameDir"]), ("Play with ExamplePlayer", "neoforge-21.8.57", str(d)))
        self.assertEqual(lp["profiles"]["mine"], {"name": "Mine", "lastVersionId": "1.21.8", "type": "custom"})
        self.assertEqual(lp["settings"], {"x": 1})
        self.assertTrue(list(self.mc.glob("launcher_profiles.json.*.bak")))
        st = S.read(d)
        self.assertEqual((st["role"], st["host"]["uuid"], st["moddy"], st["worlds"]), ("guest", UUID, "1.0.9", ["isle"]))
        # AutoModpack's first install of the host's pack keeps Moddy Friends in mods/ (it reads this before any mod)
        self.assertEqual((d / C.AMP_CLIENT).read_bytes().decode("utf-8"), C.AMP_CLIENT_NEW)
        self.assertEqual([(c["path"], c["kind"], c["created"]) for c in st["config"]], [(C.AMP_CLIENT, "pin", True)])
        out = self.out()
        self.assertIn("pick the profile \"Play with ExamplePlayer\"", out)
        self.assertIn("Ask ExamplePlayer to add your Java name to their friends list", out)
        self.assertIn("Direct Connection", out)
        self.assertIn("ExamplePlayer's other mods and settings come from ExamplePlayer's game when you first join "
                      "(AutoModpack); they stay in this profile, never in your own games.", out)
        self.assertNotIn("Essential", out)
        self.assertNotIn("mods", st)
        self.assertIn("a guardian must allow multiplayer", out)
        self.assertIn("On a player's Microsoft account", out)
        self.assertNotRegex(out, r"\b(child|parent)")

    def test_rerun_with_the_same_code_is_a_repair_and_changes_nothing(self):
        code = self.code()
        self.join(code)
        d = self.dir()
        before = {p.name: (p.stat().st_mtime_ns, p.read_bytes()) for p in (d / "mods").iterdir()}
        lp_before = self.lp.read_bytes()
        n = len(self.w.calls)
        self.log.clear()
        self.assertEqual(self.join(code), 0)
        self.assertEqual({p.name: (p.stat().st_mtime_ns, p.read_bytes()) for p in (d / "mods").iterdir()}, before)
        self.assertEqual(self.lp.read_bytes(), lp_before)
        self.assertEqual(len(self.w.calls), n)
        self.assertEqual(S.read(d)["config"][0]["created"], True)   # still the file this installer made
        (d / C.AMP_CLIENT).write_bytes(b"selected-modpack: \"x\"\npinned-mod-ids: []\n")   # AutoModpack rewrote it
        self.join(code)
        self.assertEqual((d / C.AMP_CLIENT).read_bytes(), b"selected-modpack: \"x\"\npinned-mod-ids: [moddyfriends]\n")
        (d / "mods" / "voicechat-1.21.8.jar").unlink()
        self.join(code)
        self.assertTrue((d / "mods" / "voicechat-1.21.8.jar").is_file())

    def test_no_moddy_for_the_version_warns(self):
        self.assertEqual(self.join(self.code(mc="1.21.1", neo="21.1.268", moddy=None)), 0)
        self.assertIn("Moddy is not available for Minecraft 1.21.1", self.out())
        self.assertFalse(list((self.dir("1.21.1") / "mods").glob("moddingfromamod*")))

    def test_bad_invitations_download_nothing(self):
        for code, words in ((self.code()[:-3], "invitation refused"),
                            (self.code(neo="21.8.50"), "pins NeoForge 21.8.57"),
                            (self.code(mc="1.21.4", neo="21.4.161"), "is not supported: not in this bundle"),
                            (self.code(moddy="1.0.12"), "Moddy 1.0.12"),
                            (self.code(bundle="2026-12-09.1"), "not published")):
            with self.assertRaises(core.Refuse) as c:
                self.join(code)
            self.assertIn(words, str(c.exception), code)
        self.assertFalse([c for c in self.w.calls if c.startswith("https://")])
        self.assertFalse(self.game_calls)
        self.assertFalse((self.mc / "instances").exists())

    def test_a_folder_we_did_not_make_is_refused(self):
        d = self.dir()
        (d / "saves").mkdir(parents=True)
        with self.assertRaisesRegex(core.Refuse, "not made by this installer"):
            self.join(self.code())

    def test_dry_run(self):
        self.assertEqual(self.join(self.code(), "--dry-run"), 0)
        self.assertEqual(self.game_calls, [(str(self.mc), "1.21.8", "21.8.57", True)])
        self.assertFalse((self.mc / "instances").exists())

    def test_repair_restores_only_owned_files(self):
        self.join(self.code())
        d = self.dir()
        theirs = d / "mods" / "their-mod.jar"
        theirs.write_bytes(helpers.jar("theirs"))
        (d / "mods" / "moddingfromamod-1.0.9+mc1.21.8.jar").write_bytes(b"broken")
        (d / "mods" / "e4all-1.21.8.jar").unlink()
        self.log.clear()
        self.assertEqual(self.run_cli(["repair", "--instance", str(d), "--yes"]), 0)
        st = S.read(d)
        for f in st["files"]:
            self.assertEqual(helpers.hashlib.sha256((d / f["path"]).read_bytes()).hexdigest(), f["sha256"])
        self.assertEqual(theirs.read_bytes(), helpers.jar("theirs"))
        self.assertIn("2 file(s) missing or changed", self.out())
        n = len(self.w.calls)
        self.log.clear()
        self.run_cli(["repair", "--instance", str(d), "--yes"])
        self.assertIn("nothing to do", self.out())
        self.assertEqual(len(self.w.calls), n)

    def test_repair_finds_the_install_by_itself(self):
        self.join(self.code())
        (self.dir() / "mods" / "e4all-1.21.8.jar").unlink()
        self.assertEqual(self.run_cli(["repair", "--minecraft-dir", str(self.mc), "--yes"], roots=[]), 0)
        self.assertTrue((self.dir() / "mods" / "e4all-1.21.8.jar").is_file())

    def test_uninstall_leaves_worlds_and_others_files(self):
        self.join(self.code())
        d = self.dir()
        (d / "saves" / "Our World").mkdir(parents=True)
        (d / "saves" / "Our World" / "level.dat").write_bytes(b"world")
        (d / "mods" / "their-mod.jar").write_bytes(helpers.jar("theirs"))
        (d / "options.txt").write_text("fov:90\n", encoding="utf-8")
        self.assertEqual(self.run_cli(["uninstall", "--instance", str(d), "--yes"]), 0)
        self.assertEqual(sorted(p.name for p in (d / "mods").iterdir()), ["their-mod.jar"])
        self.assertEqual(sorted(p.name for p in (d / core.REMOVED).iterdir()),
                         ["automodpack-1.21.8.jar", "e4all-1.21.8.jar", "moddingfromamod-1.0.9+mc1.21.8.jar",
                          "voicechat-1.21.8.jar"])
        self.assertEqual((d / "saves" / "Our World" / "level.dat").read_bytes(), b"world")
        self.assertTrue((d / "options.txt").is_file())
        self.assertFalse((d / C.AMP_CLIENT).exists())             # made by this installer, unchanged since
        self.assertFalse(S.path(d).exists())
        self.assertIn("The launcher profile stays", self.out())
        with self.assertRaisesRegex(core.Refuse, "installed nothing there"):
            self.run_cli(["uninstall", "--instance", str(d), "--yes"])

    def test_uninstall_leaves_a_jar_that_was_there_before(self):
        d = helpers.curseforge(self.tmp / "cf", "Pack", "1.21.8", "21.8.57")
        pre = self.w.bundle["versions"]["1.21.8"]["moddy"]["prerelease"]
        (d / "mods" / pre["asset"]).write_bytes(self.w.blobs[pre["url"]])
        self.run_cli(["host", "--instance", str(d), "--name", "exampleplayer", "--yes"], roots=[])
        self.run_cli(["uninstall", "--instance", str(d), "--yes"], roots=[])
        self.assertEqual(sorted(p.name for p in (d / "mods").iterdir()), [pre["asset"]])

    def test_a_tampered_state_file_is_refused(self):
        self.join(self.code())
        d = self.dir()
        st = json.loads(S.path(d).read_text(encoding="utf-8"))
        st["files"][0]["url"] = "https://example.invalid/evil.jar"
        S.path(d).write_text(json.dumps(st), encoding="utf-8")
        with self.assertRaisesRegex(core.Refuse, "not one this installer writes"):
            self.run_cli(["repair", "--instance", str(d), "--yes"])
        with self.assertRaises(S.BadState):
            self.join(self.code())

    def test_a_download_that_does_not_match_writes_nothing(self):
        url = self.w.bundle["versions"]["1.21.8"]["moddy"]["release"]["url"]
        self.w.blobs[url] = helpers.jar("moddingfromamod", "# tampered")
        with self.assertRaisesRegex(core.Refuse, "does not match"):
            self.join(self.code())
        self.assertFalse(list((self.dir() / "mods").glob("*.jar")) if (self.dir() / "mods").exists() else [])
        self.assertIsNone(S.read(self.dir()))

    def test_a_join_for_an_unsupported_version_gives_the_reason(self):
        with self.assertRaisesRegex(core.Refuse, "invitation refused: Minecraft 1.21.9 is not supported: "
                                                 "no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9"):
            self.join(self.code(mc="1.21.9", neo="21.9.16", moddy=None))
        self.assertEqual(self.game_calls, [])
        self.assertFalse(self.dir("1.21.9").exists())

    def test_an_older_link_with_the_hosts_mods_installs_only_the_bundle(self):
        """A v2 link (F12) still reads; its mod list is not installed: AutoModpack brings the host's mods now."""
        code = self.code(mods=["AANobbMI", "hmsBwSPX"])
        self.assertEqual(helpers.V.decode(code)["v"], 2)
        self.assertEqual(self.join(code), 0)
        self.assertEqual(sorted(p.name for p in (self.dir() / "mods").iterdir()),
                         ["automodpack-1.21.8.jar", "e4all-1.21.8.jar", "moddingfromamod-1.0.9+mc1.21.8.jar",
                          "voicechat-1.21.8.jar"])
        self.assertFalse([c for c in self.w.calls if "modrinth.com/v2" in c or c.startswith("modrinth:")])
        self.assertIn("come from ExamplePlayer's game when you first join (AutoModpack)", self.out())

    def test_invite_decode_prints_it(self):
        self.assertEqual(self.run_cli(["invite", "--decode", self.code()]), 0)
        self.assertEqual(json.loads(self.out())["host"]["name"], "ExamplePlayer")


if __name__ == "__main__":
    unittest.main()
