"""host: into fake CurseForge, Prism and Modrinth App instances (and an official-launcher profile)."""
import json, unittest

import helpers
from helpers import UUID
from moddy_friends import core, instances as I, invite as V, state as S


class Host(helpers.Case):
    def setUp(self):
        super().setUp()
        self.cf = self.tmp / "curseforge"
        self.pr = self.tmp / "prism"
        self.mr = self.tmp / "modrinth" / "profiles"
        for d in (self.cf, self.pr, self.mr):
            d.mkdir(parents=True)
        self.roots = [("CurseForge", self.cf), ("Prism", self.pr), ("Modrinth App", self.mr)]

    def host(self, inst, *extra):
        return self.run_cli(["host", "--instance", str(inst), "--name", "exampleplayer", "--yes",
                             "--minecraft-dir", str(self.mc)] + list(extra), roots=self.roots)

    def invitation(self):
        line = next(l for l in self.log if V.JOIN_URL in l)
        return V.decode(line.strip())

    def check_installed(self, game, expect_moddy="1.0.9"):
        names = sorted(p.name for p in (game / "mods").glob("*.jar"))
        want = ["automodpack-1.21.8.jar", "e4all-1.21.8.jar", "voicechat-1.21.8.jar"] + (
            [f"moddingfromamod-{expect_moddy}+mc1.21.8.jar"] if expect_moddy else [])
        for n in want:
            self.assertIn(n, names)
        st = S.read(game)
        self.assertEqual((st["role"], st["bundle"], st["mc"], st["neoforge"]), ("host", "2026-12-02.1", "1.21.8", "21.8.57"))
        self.assertEqual(st["host"], {"name": "ExamplePlayer", "uuid": UUID})
        self.assertEqual(sorted(f["name"] for f in st["files"]), sorted(want))
        inv = self.invitation()
        self.assertEqual((inv["mc"], inv["neo"], inv["bundle"], inv["moddy"]), ("1.21.8", "21.8.57", "2026-12-02.1", expect_moddy))
        self.assertEqual(inv["host"], {"name": "ExamplePlayer", "uuid": UUID})
        return st

    def test_curseforge(self):
        d = helpers.curseforge(self.cf, "My Pack", "1.21.8", "21.8.57")
        (d / "mods" / "their-mod.jar").write_bytes(helpers.jar("theirs"))
        (d / "saves" / "World").mkdir(parents=True)
        self.assertEqual(self.host(d), 0)
        self.check_installed(d)
        self.assertEqual((d / "mods" / "their-mod.jar").read_bytes(), helpers.jar("theirs"))
        self.assertIn("Add each friend to your friends list by their Java name: friends add NAME", self.out())
        self.assertIn("choose Open to LAN", self.out())
        self.assertNotIn("Essential", self.out())

    def test_prism_instance_folder_or_its_game_folder(self):
        d = helpers.prism(self.pr, "Friends", "1.21.8", "21.8.57")
        self.assertEqual(self.host(d / ".minecraft", "--no-moddy"), 0)
        self.check_installed(d / ".minecraft", expect_moddy=None)
        self.log.clear()
        self.assertEqual(self.host(d), 0)                # the instance folder works too; Moddy added now
        self.check_installed(d / ".minecraft")

    def test_modrinth_app_profile_json_and_database(self):
        d = helpers.modrinth_json(self.mr, "old-style", "1.21.8", "21.8.57")
        self.assertEqual(self.host(d), 0)
        self.check_installed(d)
        d2 = helpers.modrinth_db(self.mr.parent, "new-style", "1.21.8", "21.8.57")
        found = {i["name"]: i for i in I.discover(self.mc, self.roots)}
        self.assertEqual((found["new-style"]["mc"], found["new-style"]["neoforge"]), ("1.21.8", "21.8.57"))
        self.log.clear()
        self.assertEqual(self.host(d2), 0)
        self.check_installed(d2)

    def test_official_launcher_profile(self):
        game = self.tmp / "official-game"
        (game / "mods").mkdir(parents=True)
        (self.mc / "launcher_profiles.json").write_text(json.dumps({"profiles": {"p1": {
            "name": "NeoForge", "lastVersionId": "neoforge-21.8.57", "gameDir": str(game)}}}), encoding="utf-8")
        found = I.discover(self.mc, [])
        self.assertEqual([(i["mc"], i["neoforge"]) for i in found], [("1.21.8", "21.8.57")])
        a = helpers.friends.make_parser().parse_args(["host", "--name", "exampleplayer", "--yes", "--minecraft-dir", str(self.mc)])
        self.assertEqual(helpers.friends.run(a, net=self.w, ask=helpers.PI.Ask(True, out=self.log.append),
                                             log=self.log.append, roots=[], bundle_dir=self.w.bundle_dir), 0)
        self.check_installed(game)

    def test_an_older_copy_of_our_mod_is_moved_aside_others_untouched(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        (d / "mods" / "e4all-old.jar").write_bytes(helpers.jar("e4all", "# old"))
        (d / "mods" / "other.jar").write_bytes(helpers.jar("other"))
        self.host(d)
        self.assertFalse((d / "mods" / "e4all-old.jar").exists())
        self.assertTrue((d / "mods-replaced" / "e4all-old.jar").is_file())
        self.assertTrue((d / "mods" / "other.jar").is_file())

    def test_a_second_run_changes_nothing(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.host(d)
        before = {p.name: p.stat().st_mtime_ns for p in (d / "mods").iterdir()}
        downloads = len([c for c in self.w.calls if c.startswith("https://")])
        self.log.clear()
        self.host(d)
        self.assertEqual({p.name: p.stat().st_mtime_ns for p in (d / "mods").iterdir()}, before)
        self.assertEqual(len([c for c in self.w.calls if c.startswith("https://")]), downloads)
        self.assertIn("already there", self.out())

    def test_an_installed_pinned_moddy_is_kept_and_named_in_the_invitation(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        pre = self.w.bundle["versions"]["1.21.8"]["moddy"]["prerelease"]
        (d / "mods" / pre["asset"]).write_bytes(self.w.blobs[pre["url"]])
        self.host(d)
        self.assertEqual(self.invitation()["moddy"], "1.0.16")
        st = S.read(d)
        self.assertEqual([f["ours"] for f in st["files"] if f["key"] == "moddy"], [False])

    def test_worlds(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.host(d, "--worlds", "isle")
        self.assertEqual(self.invitation()["worlds"], ["isle"])
        self.assertTrue((d / "mods" / "moddyisle-0.1.7+mc1.21.8.jar").is_file())
        with self.assertRaisesRegex(core.Refuse, "no full release of Moddy Worlds arena"):
            self.host(d, "--worlds", "arena")
        with self.assertRaisesRegex(core.Refuse, "need Moddy"):
            self.host(d, "--worlds", "isle", "--no-moddy")
        with self.assertRaisesRegex(core.Refuse, "unknown moon"):
            self.host(d, "--worlds", "moon")

    def test_a_world_needing_a_newer_moddy_is_refused_before_anything_is_written(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        b = self.w.bundle
        b["versions"]["1.21.8"]["worlds"]["isle"]["release"]["requires_core"] = "1.0.12"
        (self.w.bundle_dir / "2026-12-02.1.json").write_text(helpers.B.dumps(b), encoding="utf-8")
        with self.assertRaisesRegex(core.Refuse, "isle 0.1.7 needs Moddy 1.0.12 or newer, and this install has Moddy 1.0.9"):
            self.host(d, "--worlds", "isle")
        self.assertFalse(list((d / "mods").iterdir()))
        self.assertIsNone(S.read(d))
        pre = b["versions"]["1.21.8"]["moddy"]["prerelease"]           # a host already on the 1.0.16 pre-release
        (d / "mods" / pre["asset"]).write_bytes(self.w.blobs[pre["url"]])
        self.host(d, "--worlds", "isle")
        self.assertEqual((self.invitation()["moddy"], self.invitation()["worlds"]), ("1.0.16", ["isle"]))

    def test_an_unsupported_version_is_refused_with_the_list(self):
        d = helpers.curseforge(self.cf, "Old", "1.21.4", "21.4.161")
        with self.assertRaises(core.Refuse) as c:
            self.host(d)
        self.assertIn("Minecraft 1.21.4", str(c.exception))
        self.assertIn("1.21.1, 1.21.8, 26.3", str(c.exception))
        self.assertFalse(list((d / "mods").iterdir()))
        self.assertIsNone(S.read(d))

    def test_minecraft_26_with_a_four_number_neoforge(self):
        d = helpers.curseforge(self.cf, "New", "26.3", "26.3.0.117")
        self.assertEqual(self.host(d), 0)
        inv = self.invitation()
        self.assertEqual((inv["mc"], inv["neo"], inv["moddy"]), ("26.3", "26.3.0.117", "1.0.9"))
        self.assertTrue((d / "mods" / "moddingfromamod-1.0.9+mc26.3.jar").is_file())

    def test_unknown_release_status(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        b = self.w.bundle
        md = b["versions"]["1.21.8"]["moddy"]
        md["unknown"], md["release"], md["prerelease"] = md["release"], None, None
        iw = b["versions"]["1.21.8"]["worlds"]["isle"]
        iw["unknown"], iw["release"] = iw["release"], None
        (self.w.bundle_dir / "2026-12-02.1.json").write_text(helpers.B.dumps(b), encoding="utf-8")
        self.host(d)
        self.assertIsNone(self.invitation()["moddy"])          # never a Moddy whose status is unknown by default
        self.assertIn("could not be checked", self.out())
        pre = md["unknown"]
        (d / "mods" / pre["asset"]).write_bytes(self.w.blobs[pre["url"]])   # but the host's own copy is kept
        self.log.clear()
        self.host(d, "--worlds", "isle")
        inv = self.invitation()
        self.assertEqual((inv["moddy"], inv["worlds"]), ("1.0.9", ["isle"]))
        self.assertIn("Moddy Worlds isle: whether 0.1.7 is a full release could not be checked", self.out())

    def test_no_moddy_for_the_version_says_so(self):
        d = helpers.curseforge(self.cf, "Old", "1.21.1", "21.1.268")
        self.assertEqual(self.host(d), 0)
        self.assertIn("Moddy is not available for Minecraft 1.21.1", self.out())
        self.assertIsNone(self.invitation()["moddy"])

    def test_name_lookup(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        with self.assertRaisesRegex(core.Refuse, "no Java Edition account named 'nobody_here'"):
            self.run_cli(["host", "--instance", str(d), "--name", "nobody_here", "--yes"], roots=self.roots)
        self.w.mojang_down = True
        with self.assertRaisesRegex(core.Refuse, "could not be reached"):
            self.host(d)
        with self.assertRaisesRegex(core.Refuse, "not a Java Edition name"):
            self.run_cli(["host", "--instance", str(d), "--name", "no", "--yes"], roots=self.roots)
        self.assertFalse(list((d / "mods").iterdir()))

    def test_dry_run_writes_nothing(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.host(d, "--dry-run")
        self.assertFalse(list((d / "mods").iterdir()))
        self.assertIsNone(S.read(d))

    def test_several_instances_need_a_choice_with_yes(self):
        helpers.curseforge(self.cf, "A", "1.21.8", "21.8.57")
        helpers.prism(self.pr, "B", "1.21.8", "21.8.57")
        with self.assertRaisesRegex(core.Refuse, "name one with --instance"):
            self.run_cli(["host", "--name", "exampleplayer", "--yes", "--minecraft-dir", str(self.mc)], roots=self.roots)

    # ── unsupported versions in the picker ─────────────────────────────────────────────────────────────────────
    def pick(self, answers, *extra):
        it = iter(answers)
        a = helpers.friends.make_parser().parse_args(["host", "--name", "exampleplayer", "--minecraft-dir", str(self.mc),
                                                      "--dry-run"] + list(extra))
        ask = helpers.PI.Ask(False, inp=lambda prompt: (self.log.append(prompt), next(it))[1], out=self.log.append)
        return helpers.friends.run(a, net=self.w, ask=ask, log=self.log.append, roots=self.roots,
                                   bundle_dir=self.w.bundle_dir)

    def test_the_picker_marks_unsupported_instances_and_never_offers_them(self):
        old = helpers.curseforge(self.cf, "Old Survival", "1.21.9", "21.9.16")      # found first
        helpers.prism(self.pr, "Friends", "1.21.8", "21.8.57")
        helpers.modrinth_json(self.mr, "Newer", "26.3", "26.3.0.117")
        self.assertEqual(self.pick(["9", ""]), 0)                 # 9 is not a choice; Enter takes the default
        out = self.out()
        self.assertIn(f"  - Old Survival  (CurseForge; Minecraft 1.21.9, NeoForge 21.9.16; {old}) -- not supported: "
                      "no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9", out)
        menu = [l for l in self.log if l.startswith("  1. ") or l.startswith("  2. ") or l.startswith("  3. ")]
        self.assertEqual(len(menu), 2)
        self.assertTrue(menu[0].startswith("  1. Friends") and menu[0].endswith("(default)"), menu)
        self.assertNotIn("Old Survival", "\n".join(menu))
        self.assertIn("Plan: Friends (Prism), Minecraft 1.21.8", out)

    def test_one_supported_instance_is_taken_and_none_is_refused_with_reasons(self):
        helpers.curseforge(self.cf, "Old Survival", "1.21.3", "21.3.95")
        helpers.prism(self.pr, "Friends", "1.21.8", "21.8.57")
        self.assertEqual(self.run_cli(["host", "--name", "exampleplayer", "--yes", "--dry-run", "--minecraft-dir",
                                       str(self.mc)], roots=self.roots), 0)
        self.assertIn("not supported: no e4all build for NeoForge; no AutoModpack", self.out())
        self.assertIn("Plan: Friends (Prism)", self.out())
        roots = [("CurseForge", self.cf)]
        with self.assertRaises(core.Refuse) as c:
            self.run_cli(["host", "--name", "exampleplayer", "--yes", "--minecraft-dir", str(self.mc)], roots=roots)
        self.assertIn("no NeoForge instance of a supported Minecraft version", str(c.exception))
        self.assertIn("Old Survival", str(c.exception))
        self.assertIn("not supported: no e4all build for NeoForge; no AutoModpack", str(c.exception))

    def test_instance_of_an_unsupported_version_gives_the_reason(self):
        d = helpers.curseforge(self.cf, "Old Survival", "1.21.9", "21.9.16")
        with self.assertRaisesRegex(core.Refuse, r"Old Survival is Minecraft 1\.21\.9, which is not supported: no "
                                                 r"AutoModpack 5\.0\.0-rc\.7 build for NeoForge 1\.21\.9\. This installer supports "
                                                 r"1\.21\.1, 1\.21\.8, 26\.3"):
            self.host(d)
        self.assertEqual(self.w.calls, [])                       # refused before any lookup or download
        self.assertIsNone(S.read(d))

    # ── --dry-run prints the link ──────────────────────────────────────────────────────────────────────────────
    def test_dry_run_prints_the_link_it_would_produce(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.host(d, "--dry-run", "--worlds", "isle")
        i = next(n for n, l in enumerate(self.log) if l.startswith("Dry run: the invitation link"))
        inv = V.decode(self.log[i + 1].strip())
        self.assertEqual((inv["mc"], inv["moddy"], inv["worlds"], inv["bundle"]), ("1.21.8", "1.0.9", ["isle"], "2026-12-02.1"))
        self.assertNotIn("Done. Your invitation link", self.out())
        self.assertFalse(list((d / "mods").iterdir()))
        self.log.clear()
        self.host(d)                                             # the real run gives the same link
        self.assertEqual(self.invitation()["worlds"], [])

    # ── uninstall puts back what host replaced ─────────────────────────────────────────────────────────────────
    def test_uninstall_puts_back_the_jars_host_replaced(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        svc = helpers.jar("voicechat", "# 2.6.27")
        (d / "mods" / "voicechat-neoforge-2.6.27.jar").write_bytes(svc)
        (d / "mods" / "other.jar").write_bytes(helpers.jar("other"))
        self.host(d)
        self.assertTrue((d / "mods-replaced" / "voicechat-neoforge-2.6.27.jar").is_file())
        self.assertEqual([r["name"] for r in S.read(d)["replaced"]], ["voicechat-neoforge-2.6.27.jar"])
        self.host(d)                                             # a second run keeps the record
        self.assertEqual([r["name"] for r in S.read(d)["replaced"]], ["voicechat-neoforge-2.6.27.jar"])
        self.log.clear()
        self.assertEqual(self.run_cli(["uninstall", "--instance", str(d), "--yes"], roots=self.roots), 0)
        self.assertEqual(sorted(p.name for p in (d / "mods").iterdir()), ["other.jar", "voicechat-neoforge-2.6.27.jar"])
        self.assertEqual((d / "mods" / "voicechat-neoforge-2.6.27.jar").read_bytes(), svc)
        self.assertIn("put back voicechat-neoforge-2.6.27.jar (from mods-replaced/)", self.out())
        self.assertFalse((d / "mods-replaced" / "voicechat-neoforge-2.6.27.jar").exists())

    def test_uninstall_without_a_record_of_replaced_jars_says_so(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        (d / "mods" / "e4all-old.jar").write_bytes(helpers.jar("e4all", "# old"))
        self.host(d)
        st = json.loads(S.path(d).read_text(encoding="utf-8"))
        del st["replaced"]                                      # as an older installer wrote it
        S.path(d).write_text(json.dumps(st), encoding="utf-8")
        self.log.clear()
        self.run_cli(["uninstall", "--instance", str(d), "--yes"], roots=self.roots)
        self.assertIn("holds no list of the jars it moved to mods-replaced/", self.out())
        self.assertTrue((d / "mods-replaced" / "e4all-old.jar").is_file())
        self.assertFalse((d / "mods" / "e4all-old.jar").exists())

    def test_uninstall_leaves_a_replaced_jar_that_changed_or_whose_name_is_taken(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        (d / "mods" / "e4all-old.jar").write_bytes(helpers.jar("e4all", "# old"))
        (d / "mods" / "voicechat-old.jar").write_bytes(helpers.jar("voicechat", "# old"))
        self.host(d)
        (d / "mods-replaced" / "e4all-old.jar").write_bytes(b"changed")
        (d / "mods" / "voicechat-old.jar").write_bytes(b"someone else's")
        self.log.clear()
        self.run_cli(["uninstall", "--instance", str(d), "--yes"], roots=self.roots)
        self.assertIn("mods-replaced/e4all-old.jar has changed", self.out())
        self.assertIn("mods/voicechat-old.jar already exists", self.out())
        self.assertEqual((d / "mods" / "voicechat-old.jar").read_bytes(), b"someone else's")
        self.assertEqual((d / "mods-replaced" / "e4all-old.jar").read_bytes(), b"changed")

    def test_a_tampered_replaced_record_is_refused(self):
        d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")
        self.host(d)
        st = json.loads(S.path(d).read_text(encoding="utf-8"))
        st["replaced"] = [{"name": "../../evil.jar", "sha256": "0" * 64, "modids": []}]
        S.path(d).write_text(json.dumps(st), encoding="utf-8")
        with self.assertRaisesRegex(core.Refuse, "replaced-jar entry"):
            self.run_cli(["uninstall", "--instance", str(d), "--yes"], roots=self.roots)

    def test_neo_to_mc(self):
        for neo, mc in (("21.8.57", "1.21.8"), ("21.1.268", "1.21.1"), ("21.11.48", "1.21.11"),
                        ("26.1.2.130", "26.1.2"), ("26.3.0.119", "26.3"), ("26.2.0.95-beta", "26.2")):
            self.assertEqual(I.mc_of_neo(neo), mc)


if __name__ == "__main__":
    unittest.main()
