"""Keep your mods (F12): the host's other mods found on a fake Modrinth, carried in a v2 invitation, installed by join."""
import json, unittest

import helpers
from moddy_friends import invite as V, modrinth as M, state as S


class Snapshot(helpers.Case):
    def setUp(self):
        super().setUp()
        self.cf = self.tmp / "curseforge"
        self.cf.mkdir()
        self.roots = [("CurseForge", self.cf)]
        self.inst = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.mods = self.inst / "mods"

    def put(self, name, data):
        (self.mods / name).write_bytes(data)

    def host(self, *extra):
        return self.run_cli(["host", "--instance", str(self.inst), "--name", "exampleplayer", "--yes",
                             "--minecraft-dir", str(self.mc)] + list(extra), roots=self.roots)

    def invitation(self):
        return V.decode(next(l for l in self.log if V.JOIN_URL in l).strip())

    def test_matched_unmatched_server_only_disabled(self):
        self.put("sodium.jar", self.w.add_mod(1, "sodium", title="Sodium"))
        self.put("jei.jar", self.w.add_mod(2, "jei", title="Just Enough Items"))
        self.put("serverthing.jar", self.w.add_mod(3, "serverthing", title="Server Thing", client_side="unsupported"))
        self.put("homemade.jar", helpers.jar("homemade", 'displayName="My Homemade Mod"\n'))
        self.put("nameless.jar", helpers.jar("nameless"))
        self.put("fabriconly.jar", self.w.add_mod(4, "fabriconly", title="Fabric Only", loaders=("fabric",)))
        self.put("oldversion.jar", self.w.add_mod(5, "oldversion", mc="1.21.6", title="Old Label"))   # the same file
        self.put("off.jar.disabled", self.w.add_mod(6, "off"))
        self.assertEqual(self.host(), 0)
        inv = self.invitation()
        self.assertEqual((inv["v"], inv["mods"]), (2, ["VER00001", "VER00002", "VER00005"]))
        out = self.out()
        self.assertIn("Your friends get your 3 other mods too (from Modrinth):\n  + Just Enough Items\n"
                      "  + Old Label (listed for 1.21.6)\n  + Sodium", out)
        self.assertIn("Not shared, server-only on Modrinth: Server Thing.", out)
        self.assertIn("These 2 mods aren't on Modrinth, so your friends need to add them themselves:\n"
                      "  - My Homemade Mod\n  - nameless.jar", out)
        self.assertIn("This 1 mod is on Modrinth, but not as a NeoForge download, so your friends need to add it "
                      "themselves:\n  - fabriconly.jar", out)
        self.assertNotIn("off", inv["mods"])
        self.assertNotIn("VER00006", out)
        st = S.read(self.inst)
        self.assertEqual(st["mods"], ["VER00001", "VER00002", "VER00005"])
        self.assertEqual(st["mod_notes"], {"VER00005": "listed for 1.21.6"})
        # one version_files call and one projects call, and nothing is uploaded: only hashes leave the machine
        self.assertEqual([c for c in self.w.calls if c.startswith("modrinth:")],
                         ["modrinth:version_files", "modrinth:projects"])

    def test_the_host_is_warned_of_a_dependency_that_is_not_shared(self):
        req = lambda pid: {"project_id": pid, "version_id": None, "dependency_type": "required"}
        self.w.add_mod(9, "lib", title="Some Library")                         # on Modrinth, not in the host's game
        self.put("jei.jar", self.w.add_mod(2, "jei", title="Just Enough Items", deps=[
            req("PRJ00009"), req("PRJ00001"), {"project_id": "PRJ00008", "version_id": None, "dependency_type": "optional"}]))
        self.put("sodium.jar", self.w.add_mod(1, "sodium", title="Sodium"))   # shared: satisfies PRJ00001
        ess = M.project_of(self.w.bundle["versions"]["1.21.8"]["mods"]["essential"]["url"])
        self.put("addon.jar", self.w.add_mod(3, "addon", title="Addon", deps=[req(ess)]))   # the bundle's: satisfied
        self.assertEqual(self.host(), 0)
        out = self.out()
        self.assertIn("NOTE: Just Enough Items needs Some Library, which is not in your link: your friends need to add it "
                      "themselves (or add it to your game and run host again).", out)
        self.assertEqual(out.count("needs "), 1)
        self.assertEqual(self.invitation()["mods"], ["VER00001", "VER00002", "VER00003"])

    def test_our_own_jars_are_not_shared_or_listed(self):
        self.assertEqual(self.host("--worlds", "isle"), 0)
        self.assertEqual(self.invitation()["v"], 1)                          # no other mods: a v1 code
        self.assertNotIn("modrinth:version_files", self.w.calls)             # and Modrinth is not asked
        self.assertNotIn("aren't on Modrinth", self.out())

    def test_dry_run_shares_too_and_writes_nothing(self):
        self.put("sodium.jar", self.w.add_mod(1, "sodium"))
        self.assertEqual(self.host("--dry-run"), 0)
        self.assertEqual(self.invitation()["mods"], ["VER00001"])
        self.assertIsNone(S.read(self.inst))

    def test_modrinth_down_is_a_note_not_a_failure(self):
        self.put("sodium.jar", self.w.add_mod(1, "sodium"))
        self.w.modrinth_down = True
        self.assertEqual(self.host(), 0)
        self.assertEqual(self.invitation()["v"], 1)
        self.assertIn("Modrinth could not be reached", self.out())
        self.assertIn("Run host again later", self.out())

    def test_more_than_300(self):
        for n in range(1, 303):
            self.put(f"m{n}.jar", self.w.add_mod(n, f"m{n}"))
        self.assertEqual(self.host(), 0)
        inv = self.invitation()
        self.assertEqual(len(inv["mods"]), 300)
        self.assertIn("These 2 mods are more than the 300 an invitation can carry", self.out())


class Join(helpers.Case):
    def setUp(self):
        super().setUp()
        (self.mc / "launcher_profiles.json").write_text(json.dumps({"profiles": {}}), encoding="utf-8")

    def game(self, net, plat, mcdir, mc, neo, dry, log):
        return f"neoforge-{neo}"

    def join(self, code, *extra):
        return self.run_cli(["join", code, "--yes", "--minecraft-dir", str(self.mc)] + list(extra), game=self.game)

    def dir(self):
        return self.mc / "instances" / "moddy-friends-exampleplayer-1.21.8"

    def jars(self):
        return sorted(p.name for p in (self.dir() / "mods").glob("*.jar"))

    def test_fit_unfit_gone_and_deps(self):
        self.w.add_mod(1, "sodium", title="Sodium", filename="sodium neoforge [1.0].jar")
        self.w.add_mod(2, "jei", title="Just Enough Items", deps=[{"project_id": "PRJ00009", "version_id": None,
                                                                    "dependency_type": "required"},
                                                                   {"project_id": "PRJ00001", "version_id": None,
                                                                    "dependency_type": "required"},
                                                                   {"project_id": "PRJ00008", "version_id": None,
                                                                    "dependency_type": "optional"}])
        self.w.add_mod(3, "fabriconly", title="Fabric Only", loaders=("fabric",))
        self.w.add_mod(9, "lib", title="Some Library")
        self.w.add_mod(5, "oldlabel", mc="1.21.6", title="Old Label")                 # listed for 1.21.6 only: installed
        code = self.code(mods=["VER00001", "VER00002", "VER00003", "VER00004", "VER00005"])   # VER00004: not on Modrinth
        self.assertEqual(self.join(code), 0)
        self.assertEqual(self.jars(), ["essential-1.21.8.jar", "jei-2.jar", "moddingfromamod-1.0.9+mc1.21.8.jar",
                                       "oldlabel-5.jar", "sodium_neoforge__1.0_.jar", "voicechat-1.21.8.jar"])
        out = self.out()
        self.assertIn("ExamplePlayer's other mods: 3 of 5 from Modrinth:\n  + Sodium\n  + Just Enough Items\n"
                      "  + Old Label (listed for 1.21.6)", out)
        self.assertIn("NOTE: Fabric Only: Modrinth does not list this version for NeoForge, so it is skipped", out)
        self.assertIn("NOTE: mod VER00004: Modrinth no longer has it, so it is skipped", out)
        self.assertIn("NOTE: Just Enough Items needs Some Library, which is not in ExamplePlayer's list: it is not added "
                      "automatically", out)
        self.assertNotIn("lib-9.jar", self.jars())
        st = S.read(self.dir())
        self.assertEqual(st["mods"], ["VER00001", "VER00002", "VER00003", "VER00004", "VER00005"])
        self.assertEqual(st["mod_notes"], {"VER00005": "listed for 1.21.6"})
        by = {f["key"]: f for f in st["files"]}
        self.assertEqual(by["mod-VER00001"]["name"], "sodium_neoforge__1.0_.jar")
        self.assertTrue(by["mod-VER00001"]["url"].startswith("https://cdn.modrinth.com/data/PRJ00001/versions/VER00001/"))
        self.assertTrue(by["mod-VER00002"]["ours"])
        self.assertEqual(len(by["mod-VER00002"]["sha512"]), 128)
        # one versions call; downloads from cdn.modrinth.com only
        self.assertEqual(self.w.calls.count("modrinth:versions"), 1)
        self.assertTrue(all(c.startswith(("https://cdn.modrinth.com/", "https://github.com/", "modrinth:"))
                            for c in self.w.calls))

    def test_a_bad_hash_skips_that_mod_only(self):
        self.w.add_mod(1, "sodium")
        self.w.add_mod(2, "jei")
        v = self.w.mr_versions["VER00002"]
        self.w.blobs[v["files"][0]["url"]] = helpers.jar("tampered")
        self.assertEqual(self.join(self.code(mods=["VER00001", "VER00002"])), 0)
        self.assertIn("sodium-1.jar", self.jars())
        self.assertNotIn("jei-2.jar", self.jars())
        self.assertIn("skipped jei-2.jar: its sha512 does not match", self.out())
        self.assertNotIn("mod-VER00002", {f["key"] for f in S.read(self.dir())["files"]})

    def test_the_hosts_list_changes(self):
        self.w.add_mod(1, "sodium")
        self.w.add_mod(2, "jei")
        self.w.add_mod(3, "emi")
        self.assertEqual(self.join(self.code(mods=["VER00001", "VER00002"])), 0)
        (self.dir() / "mods" / "my-own.jar").write_bytes(helpers.jar("mine"))
        self.log.clear()
        self.assertEqual(self.join(self.code(mods=["VER00002", "VER00003"])), 0)
        self.assertEqual(self.jars(), ["emi-3.jar", "essential-1.21.8.jar", "jei-2.jar",
                                       "moddingfromamod-1.0.9+mc1.21.8.jar", "my-own.jar", "voicechat-1.21.8.jar"])
        self.assertTrue((self.dir() / "mods-removed-moddy-friends" / "sodium-1.jar").is_file())
        self.assertIn("moved sodium-1.jar to mods-removed-moddy-friends/", self.out())
        # repair puts back a shared mod; uninstall moves every one out and leaves the player's own jar
        (self.dir() / "mods" / "emi-3.jar").unlink()
        self.log.clear()
        self.assertEqual(self.run_cli(["repair", "--instance", str(self.dir()), "--yes"]), 0)
        self.assertIn("emi-3.jar", self.jars())
        self.assertEqual(self.run_cli(["uninstall", "--instance", str(self.dir()), "--yes"]), 0)
        self.assertEqual(self.jars(), ["my-own.jar"])

    def test_modrinth_down_keeps_what_was_installed(self):
        self.w.add_mod(1, "sodium")
        code = self.code(mods=["VER00001"])
        self.assertEqual(self.join(code), 0)
        self.w.modrinth_down = True
        self.log.clear()
        self.assertEqual(self.join(code), 0)
        self.assertIn("sodium-1.jar", self.jars())
        self.assertIn("Modrinth could not be reached", self.out())
        self.assertIn("mod-VER00001", {f["key"] for f in S.read(self.dir())["files"]})

    def test_a_bundle_mod_listed_by_the_host_is_not_installed_twice(self):
        ess = self.w.bundle["versions"]["1.21.8"]["mods"]["essential"]["url"]
        self.w.add_mod(1, "essential2")
        self.w.mr_versions["VER00001"]["project_id"] = M.project_of(ess)
        self.assertEqual(self.join(self.code(mods=["VER00001"])), 0)
        self.assertIn("one of the shared set's own mods", self.out())

    def test_listed_note(self):
        v = lambda *g: {"game_versions": list(g)}
        self.assertIsNone(M.listed_note(v("1.21.6", "1.21.8"), "1.21.8"))
        self.assertEqual(M.listed_note(v("1.21.6"), "1.21.8"), "listed for 1.21.6")
        self.assertEqual(M.listed_note(v("1.21.10", "1.21.9", "1.21.6", "1.21.5"), "1.21.8"),
                         "listed for 1.21.6, 1.21.9, 1.21.10 and older")
        self.assertEqual(M.listed_note(v("25w02a"), "1.21.8"), "listed for other Minecraft versions")

    def test_a_hash_mismatch_or_a_loader_mismatch_is_still_refused(self):
        self.w.add_mod(1, "fab", loaders=("fabric",), mc="1.21.8")
        self.w.add_mod(2, "bad", mc="1.21.6")
        self.w.blobs[self.w.mr_versions["VER00002"]["files"][0]["url"]] = helpers.jar("tampered")
        self.assertEqual(self.join(self.code(mods=["VER00001", "VER00002"])), 0)
        self.assertNotIn("fab-1.jar", self.jars())
        self.assertNotIn("bad-2.jar", self.jars())
        self.assertIn("does not list this version for NeoForge", self.out())
        self.assertIn("skipped bad-2.jar: its sha512 does not match the one Modrinth gives", self.out())

    def test_local_name(self):
        self.assertEqual(M.local_name("a b(1).jar"), "a_b_1_.jar")
        self.assertIsNone(M.local_name("x.zip"))
        self.assertIsNone(M.local_name(".jar"))
        self.assertIsNone(M.local_name(None))


if __name__ == "__main__":
    unittest.main()
