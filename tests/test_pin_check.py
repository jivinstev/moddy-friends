"""tools/pin-check.py's plan: which bundle changes the pin check covers, and which go to the end-to-end test (F26)."""
import copy
import importlib.util
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
_spec = importlib.util.spec_from_file_location("pin_check", ROOT / "tools" / "pin-check.py")
PC = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(PC)


def bundle():
    pin = {"version": "1.0.9", "tag": "moddingfromamod-1.0.9-mc1.21.8", "asset": "a.jar", "url": "u", "sha256": "0" * 64,
           "size": 1}
    v = {"neoforge": "21.8.57", "neoforge_from": "Moddy", "mods": {"e4all": {"version_number": "2.5.5"}},
         "moddy": {"release": dict(pin), "prerelease": None, "unknown": None},
         "worlds": {"isle": {"release": None, "prerelease": None, "unknown": None}}}
    return {"id": "2026-12-05.1", "mods": {"e4all": {"name": "e4all"}},
            "versions": {"1.21.8": v, "26.3": copy.deepcopy(v)}, "solo": {}}


class Plan(unittest.TestCase):
    def test_a_moddy_or_worlds_bump_is_the_pin_check_s_on_the_versions_it_moved(self):
        a = bundle()
        b = copy.deepcopy(a)
        b["versions"]["26.3"]["moddy"]["release"]["version"] = "1.0.23"
        b["versions"]["1.21.8"]["worlds"]["isle"]["release"] = {"version": "0.1.8"}
        p = PC.plan(b, a)
        self.assertEqual(p["kind"], "pins")
        self.assertEqual(p["versions"], ["1.21.8", "26.3"])

    def test_a_multiplayer_mod_moving_is_the_e2e_s(self):
        a = bundle()
        b = copy.deepcopy(a)
        b["versions"]["1.21.8"]["mods"]["e4all"]["version_number"] = "2.6.0"
        b["versions"]["1.21.8"]["moddy"]["release"]["version"] = "1.0.23"
        self.assertEqual(PC.plan(b, a)["kind"], "e2e")

    def test_moddy_friends_or_the_mods_entry_moving_is_the_e2e_s(self):
        a = bundle()
        b = copy.deepcopy(a)
        b["mods"]["e4all"]["version"] = "2.5.5"
        self.assertEqual(PC.plan(b, a)["kind"], "e2e")

    def test_a_new_version_is_the_e2e_s(self):
        a = bundle()
        b = copy.deepcopy(a)
        b["versions"]["1.21.10"] = copy.deepcopy(b["versions"]["1.21.8"])
        self.assertEqual(PC.plan(b, a)["kind"], "e2e")

    def test_nothing_moved_is_none_and_no_bundle_before_is_the_e2e_s(self):
        a = bundle()
        self.assertEqual(PC.plan(copy.deepcopy(a), a)["kind"], "none")
        self.assertEqual(PC.plan(a, None)["kind"], "e2e")

    def test_just_moddy_moving_on_a_friends_version_is_checked_there(self):
        a = bundle()
        b = copy.deepcopy(a)
        b["solo"] = {"26.3": {"neoforge": "26.3.0.117", "moddy": {"version": "1.0.23"}}}
        p = PC.plan(b, a)
        self.assertEqual((p["kind"], p["versions"]), ("pins", ["26.3"]))

    def test_the_committed_bundles_plan(self):
        # the first interim pick of whole ladders (F26) is a pins-only bump on the six versions with Moddy
        new = PC.B.load_local("2026-12-05.4", ROOT / "bundles")
        base = PC.B.load_local("2026-12-05.3", ROOT / "bundles")
        p = PC.plan(new, base)
        self.assertEqual(p["kind"], "pins")
        self.assertEqual(p["versions"], ["1.21.8", "1.21.10", "1.21.11", "26.1.2", "26.2", "26.3"])


if __name__ == "__main__":
    unittest.main()


class ShutdownVerdict(unittest.TestCase):
    """#54: an abort after the world was saved is a warning; an abort before it, or any other exit, still fails."""
    SAVED = ["[Server thread/INFO] [minecraft/MinecraftServer]: Saving worlds\n",
             "[Server thread/INFO] [minecraft/MinecraftServer]: All dimensions are saved\n"]

    def test_a_clean_exit_is_no_problem_and_no_warning(self):
        self.assertEqual(PC.shutdown_verdict(0, self.SAVED), (None, None))

    def test_an_abort_after_the_save_is_a_warning(self):
        problem, warning = PC.shutdown_verdict(-6, self.SAVED)
        self.assertIsNone(problem)
        self.assertIn("exited -6", warning)

    def test_an_abort_before_the_save_still_fails(self):
        problem, warning = PC.shutdown_verdict(-6, self.SAVED[:1])
        self.assertEqual(problem, "the server stopped with exit -6")
        self.assertIsNone(warning)

    def test_the_older_save_line_counts_too(self):
        self.assertIsNone(PC.shutdown_verdict(1, ["ThreadedAnvilChunkStorage: All chunks are saved\n"])[0])
