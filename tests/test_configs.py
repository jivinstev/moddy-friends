"""The settings an install writes (configs.py): e4all's two keys and AutoModpack's server.conf (a host's), AutoModpack's
client.conf pin (host and friend), and what repair
and uninstall do with them. The expected bytes come from tests/fixtures/configs/, which the Java tests read too."""
import json, unittest

import helpers
from moddy_friends import configs as C, state as S

FIX = helpers.ROOT / "tests" / "fixtures" / "configs"


def fixture(name):
    return (FIX / name).read_bytes().decode("utf-8")


class Keys(unittest.TestCase):
    def test_the_shared_fixtures(self):
        cases = json.loads(fixture("set-keys.json"))
        self.assertTrue(cases)
        for c in cases:
            self.assertEqual(C.set_keys(c["in"], C.E4ALL_KEYS), c["out"], c["why"])

    def test_only_our_keys_change_and_only_above_the_first_table(self):
        text = "# e4all\nofflineMode = true\nwelcomeShown=false\nport = 25565\n[advanced]\nofflineMode = true\n"
        self.assertEqual(C.set_keys(text, C.E4ALL_KEYS),
                         "# e4all\nofflineMode = false\nwelcomeShown = true\nport = 25565\n[advanced]\nofflineMode = true\n")

    def test_a_file_that_already_says_it_is_left_byte_for_byte(self):
        text = "welcomeShown = true   # seen\r\nofflineMode   =   false\r\n"
        self.assertEqual(C.set_keys(text, C.E4ALL_KEYS), text)
        self.assertTrue(C.keys_ok(text, C.E4ALL_KEYS))

    def test_missing_keys_go_at_the_top_in_the_files_line_ending(self):
        self.assertEqual(C.set_keys("port = 1\r\n", C.E4ALL_KEYS), "offlineMode = false\r\nwelcomeShown = true\r\nport = 1\r\n")

    def test_the_new_files_are_the_shared_fixtures(self):
        self.assertEqual(C.E4ALL_NEW, fixture("e4all.toml"))
        self.assertEqual(C.AMP_NEW, fixture("server.conf"))

    def test_the_shared_exclude_fixtures(self):
        cases = json.loads(fixture("amp-exclude.json"))
        self.assertTrue(cases)
        for c in cases:
            self.assertEqual(C.amp_exclude(c["in"], [C.OWN_JAR]), c["out"], c["why"])
        same = cases[2]["in"]
        self.assertIs(C.amp_exclude(same, [C.OWN_JAR]), same)     # unchanged: the same string, so no write

    def test_the_new_server_conf_leaves_moddy_friends_out(self):
        self.assertEqual(C.amp_exclude(C.AMP_NEW, [C.OWN_JAR]), C.AMP_NEW)

    def test_the_shared_pin_fixtures(self):
        cases = json.loads(fixture("amp-pin.json"))
        self.assertTrue(cases)
        for c in cases:
            self.assertEqual(C.amp_pin(c["in"], C.OWN_ID), c["out"], c["why"])
        same = cases[3]["in"]
        self.assertIs(C.amp_pin(same, C.OWN_ID), same)            # unchanged: the same string, so no write
        self.assertEqual(C.amp_pin("", C.OWN_ID), C.AMP_CLIENT_NEW)

    def test_entries(self):
        good = {"path": C.E4ALL, "kind": "keys", "created": True, "sha256": "0" * 64}
        self.assertTrue(C.check_entry(good))
        for bad in ({**good, "path": "../x"}, {**good, "kind": "file"}, {**good, "created": "yes"},
                    {**good, "sha256": "x"}, "config"):
            self.assertFalse(C.check_entry(bad), bad)


class Host(helpers.Case):
    def setUp(self):
        super().setUp()
        self.cf = self.tmp / "curseforge"
        self.cf.mkdir()
        self.d = helpers.curseforge(self.cf, "Pack", "1.21.8", "21.8.57")

    def host(self, *extra):
        return self.run_cli(["host", "--instance", str(self.d), "--name", "exampleplayer", "--yes",
                             "--minecraft-dir", str(self.mc)] + list(extra), roots=[("CurseForge", self.cf)])

    def test_a_fresh_instance_gets_both_files(self):
        self.assertEqual(self.host(), 0)
        self.assertEqual((self.d / C.E4ALL).read_bytes().decode("utf-8"), C.E4ALL_NEW)
        self.assertEqual((self.d / C.AMP).read_bytes().decode("utf-8"), C.AMP_NEW)
        self.assertEqual((self.d / C.AMP_CLIENT).read_bytes().decode("utf-8"), C.AMP_CLIENT_NEW)
        self.assertEqual([(c["path"], c["kind"], c["created"]) for c in S.read(self.d)["config"]],
                         [(C.E4ALL, "keys", True), (C.AMP, "file", True), (C.AMP_CLIENT, "pin", True)])
        self.assertIn("config/e4all/e4all.toml: Online Mode on", self.out())
        self.assertNotIn("mods", S.read(self.d))                  # F12's list is retired

    def test_an_existing_e4all_file_keeps_every_other_line(self):
        p = self.d / C.E4ALL
        p.parent.mkdir(parents=True)
        p.write_bytes(b"offlineMode = true\nport = 25565\nwelcomeShown = false\n[extra]\nx = 1\n")
        self.host()
        self.assertEqual(p.read_bytes(), b"offlineMode = false\nport = 25565\nwelcomeShown = true\n[extra]\nx = 1\n")
        self.assertEqual(S.read(self.d)["config"][0], {"path": C.E4ALL, "kind": "keys", "created": False, "sha256": None})
        self.log.clear()
        self.run_cli(["uninstall", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)])
        self.assertTrue(p.is_file())                              # not ours to delete

    def test_an_existing_server_conf_is_the_hosts(self):
        p = self.d / C.AMP
        p.parent.mkdir(parents=True)
        p.write_bytes(b"modpack { name: \"mine\" }\n")
        self.host()
        self.assertEqual(p.read_bytes(), b"modpack { name: \"mine\" }\n")
        self.assertIn("NOTE: automodpack/server.conf has no one-line exclude list: AutoModpack's settings are left as you "
                      "have them", self.out())
        self.log.clear()
        self.host()                                               # a second run keeps saying it
        self.assertIn("NOTE: automodpack/server.conf has no one-line exclude list", self.out())
        self.run_cli(["uninstall", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)])
        self.assertTrue(p.is_file())

    def test_an_existing_server_conf_gets_only_the_exclusion(self):
        p = self.d / C.AMP
        p.parent.mkdir(parents=True)
        mine = "bind-port: 9\r\nmodpack: {\r\n  General: {\r\n    main: {\r\n      exclude: [kubejs/server_scripts/**]\r\n    }\r\n  }\r\n}\r\n"
        p.write_bytes(mine.encode("utf-8"))
        self.host()
        want = mine.replace("kubejs/server_scripts/**]", 'kubejs/server_scripts/**, "mods/moddyfriends*.jar"]')
        self.assertEqual(p.read_bytes().decode("utf-8"), want)
        self.assertIn("  automodpack/server.conf: Moddy Friends left out of your friends' pack", self.out())
        self.assertEqual(S.read(self.d)["config"][1], {"path": C.AMP, "kind": "file", "created": False, "sha256": None})
        self.log.clear()
        self.host()                                               # already there: no write, no note
        self.assertEqual(p.read_bytes().decode("utf-8"), want)
        self.assertNotIn("Moddy Friends left out", self.out())
        p.write_bytes(mine.encode("utf-8"))                       # AutoModpack, or the host, dropped it
        self.log.clear()
        self.assertEqual(self.run_cli(["repair", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)]), 0)
        self.assertEqual(p.read_bytes().decode("utf-8"), want)
        self.assertIn("  put back automodpack/server.conf", self.out())
        self.run_cli(["uninstall", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)])
        self.assertTrue(p.is_file())                              # the host's file: never deleted

    def test_a_second_run_changes_nothing_and_keeps_created(self):
        self.host()
        first = S.read(self.d)["config"]
        before = {c: (self.d / c).stat().st_mtime_ns for c in C.PATHS}
        self.log.clear()
        self.host()
        self.assertEqual(S.read(self.d)["config"], first)
        self.assertEqual({c: (self.d / c).stat().st_mtime_ns for c in C.PATHS}, before)
        self.assertNotIn("NOTE: automodpack", self.out())

    def test_repair_puts_back_our_keys_and_our_files_only(self):
        self.host()
        e4 = self.d / C.E4ALL
        e4.write_bytes(b"offlineMode = true\nwelcomeShown = true\nport = 1\n")   # someone turned Online Mode off
        (self.d / C.AMP).unlink()
        self.log.clear()
        self.assertEqual(self.run_cli(["repair", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)]), 0)
        self.assertEqual(e4.read_bytes(), b"offlineMode = false\nwelcomeShown = true\nport = 1\n")
        self.assertEqual((self.d / C.AMP).read_bytes().decode("utf-8"), C.AMP_NEW)
        self.assertIn("  put back config/e4all/e4all.toml", self.out())
        self.assertIn("  put back automodpack/server.conf", self.out())

    def test_an_existing_client_conf_gets_only_the_pin_and_repair_keeps_it(self):
        p = self.d / C.AMP_CLIENT
        p.parent.mkdir(parents=True)
        mine = "selected-modpack: \"x\"\r\npinned-mod-ids: [jei]\r\n"
        p.write_bytes(mine.encode("utf-8"))
        self.host()
        want = "selected-modpack: \"x\"\r\npinned-mod-ids: [jei, moddyfriends]\r\n"
        self.assertEqual(p.read_bytes().decode("utf-8"), want)
        self.assertIn("  automodpack/client.conf: AutoModpack keeps Moddy Friends in your mods folder", self.out())
        self.assertEqual(S.read(self.d)["config"][2], {"path": C.AMP_CLIENT, "kind": "pin", "created": False, "sha256": None})
        p.write_bytes(mine.encode("utf-8"))                       # the player dropped it
        self.log.clear()
        self.assertEqual(self.run_cli(["repair", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)]), 0)
        self.assertEqual(p.read_bytes().decode("utf-8"), want)
        self.assertIn("  put back automodpack/client.conf", self.out())
        self.run_cli(["uninstall", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)])
        self.assertTrue(p.is_file())                              # the player's file: never deleted

    def test_a_client_conf_list_over_several_lines_is_left_alone(self):
        p = self.d / C.AMP_CLIENT
        p.parent.mkdir(parents=True)
        p.write_bytes(b"pinned-mod-ids: [\n  jei\n]\n")
        self.host()
        self.assertEqual(p.read_bytes(), b"pinned-mod-ids: [\n  jei\n]\n")
        self.assertIn("NOTE: automodpack/client.conf has no one-line pinned-mod-ids list", self.out())

    def test_uninstall_deletes_only_unchanged_files_it_made(self):
        self.host()
        (self.d / C.E4ALL).write_bytes(b"offlineMode = false\nwelcomeShown = true\nport = 7\n")   # e4all rewrote it
        self.log.clear()
        self.run_cli(["uninstall", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)])
        self.assertTrue((self.d / C.E4ALL).is_file())
        self.assertFalse((self.d / C.AMP).exists())
        self.assertIn("  removed automodpack/server.conf (nothing had changed it)", self.out())

    def test_a_tampered_config_record_is_refused(self):
        self.host()
        st = json.loads(S.path(self.d).read_text(encoding="utf-8"))
        st["config"] = [{"path": "../../evil", "kind": "file", "created": True, "sha256": None}]
        S.path(self.d).write_text(json.dumps(st), encoding="utf-8")
        with self.assertRaisesRegex(helpers.friends.core.Refuse, "settings entry"):
            self.run_cli(["uninstall", "--instance", str(self.d), "--yes"], roots=[("CurseForge", self.cf)])


if __name__ == "__main__":
    unittest.main()
