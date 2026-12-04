"""The friends list (friendlist.py) and the `friends` command. The cases in tests/fixtures/friends/ are replayed by the
Java tests too (FriendListTest), so the two installers read and write the file the same way, byte for byte."""
import json, pathlib, tempfile, unittest

import helpers
from helpers import UUID
from moddy_friends import core, friendlist as FL

FIX = helpers.ROOT / "tests" / "fixtures" / "friends"


def load(name):
    return json.loads((FIX / name).read_bytes().decode("utf-8"))


class Cases(unittest.TestCase):
    def test_the_shared_cases(self):
        cases = load("cases.json")
        self.assertGreater(len(cases), 15)
        for c in cases:
            with self.subTest(c["why"]), tempfile.TemporaryDirectory() as d:
                p = pathlib.Path(d).resolve() / "friends.json"
                if c["before"] is not None:
                    p.write_bytes(c["before"].encode("utf-8"))
                op = c["op"]
                try:
                    if op[0] == "add":
                        got = list(FL.add(p, op[1], op[2], op[3]))
                    elif op[0] == "remove":
                        e = FL.remove(p, op[1])
                        got = e and e["uuid"]
                    elif op[0] == "list":
                        got = [e["uuid"] for e in FL.ordered(FL.read(p))]
                    else:
                        got = [list(x) for x in FL.refresh(p, op[1])]
                    self.assertNotIn("error", c)
                    self.assertEqual(got, c["result"])
                except FL.BadFriends as e:
                    self.assertEqual(str(e), c.get("error", "(no error expected)").replace("{path}", str(p)))
                after = p.read_bytes().decode("utf-8") if p.exists() else None
                self.assertEqual(after, c["before"] if c["after"] is None else c["after"])
                self.assertEqual(sorted(x.name for x in p.parent.iterdir()), ["friends.json"] if after is not None else [])

    def test_the_shared_paths(self):
        for c in load("paths.json"):
            got = FL.default_path(c["env"], c["platform"], c["home"])
            self.assertEqual(got.as_posix(), c["want"], c)


class Merge(unittest.TestCase):
    def test_a_change_is_made_to_the_file_as_it_is_then(self):
        with tempfile.TemporaryDirectory() as d:
            p = pathlib.Path(d) / "x" / "friends.json"
            FL.add(p, "0" * 31 + "1", "One", "2026-12-04T00:00:00Z")
            # the game adds a friend behind this installer's back
            doc = json.loads(p.read_text(encoding="utf-8"))
            doc["friends"].append({"uuid": "0" * 31 + "2", "name": "Two", "added": "2026-12-04T00:00:01Z", "by": "mod"})
            p.write_text(json.dumps(doc), encoding="utf-8")
            FL.add(p, "0" * 31 + "3", "Three", "2026-12-04T00:00:02Z")
            names = [e["name"] for e in FL.read(p)["friends"]]
            self.assertEqual(names, ["One", "Two", "Three"])
            self.assertEqual(FL.read(p)["friends"][1]["by"], "mod")
            self.assertEqual(p.read_text(encoding="utf-8"), FL.dumps(FL.read(p)))


class Command(helpers.Case):
    def setUp(self):
        super().setUp()
        self.ff = self.tmp / "data" / "moddy-friends" / "friends.json"
        self.w.accounts["bea_2"] = {"id": "fedcba98-7654-3210-fedc-ba9876543210", "name": "Bea_2"}

    def friends(self, *argv):
        return self.run_cli(["friends"] + list(argv) + ["--friends-file", str(self.ff)])

    def test_add_list_remove(self):
        self.assertEqual(self.friends("list"), 0)
        self.assertEqual(self.log, ["Your friends list is empty: add a friend by their Java name with: friends add NAME",
                                    f"(kept in {self.ff})"])
        self.log.clear()
        self.assertEqual(self.friends("add", "exampleplayer"), 0)
        self.assertEqual(self.friends("add", "BEA_2"), 0)
        self.assertEqual(self.friends("add", "ExamplePlayer"), 0)
        self.assertEqual(self.log, ["Added ExamplePlayer to your friends.", "Added Bea_2 to your friends.",
                                    "ExamplePlayer is already on your friends list."])
        self.log.clear()
        self.friends("list")
        self.assertEqual(self.log, ["Your friends (2): only they can join the games you host.",
                                    "  Bea_2  fedcba9876543210fedcba9876543210", f"  ExamplePlayer  {UUID}",
                                    f"(kept in {self.ff})"])
        self.log.clear()
        self.assertEqual(self.friends("remove", "bea_2"), 0)
        self.assertEqual(self.friends("remove", UUID), 0)
        self.assertEqual(self.log, ["Removed Bea_2 from your friends.", "Removed ExamplePlayer from your friends."])
        self.assertEqual(FL.read(self.ff)["friends"], [])

    def test_a_renamed_account_is_updated(self):
        self.friends("add", "exampleplayer")
        self.w.accounts["newname"] = {"id": UUID, "name": "NewName"}
        self.log.clear()
        self.friends("add", "newname")
        self.assertEqual(self.log, ["NewName is already on your friends list (as ExamplePlayer): the name is updated."])

    def test_refusals_in_the_existing_words(self):
        with self.assertRaisesRegex(core.Refuse, r"'x!' is not a Java Edition name \(3-16 letters, digits or _\)"):
            self.friends("add", "x!")
        with self.assertRaisesRegex(core.Refuse, "there is no Java Edition account named 'nobody_here': check the "
                                                 r"spelling \(it is their in-game name\)"):
            self.friends("add", "nobody_here")
        self.w.mojang_down = True
        with self.assertRaisesRegex(core.Refuse, "Mojang's name lookup could not be reached"):
            self.friends("add", "exampleplayer")
        with self.assertRaisesRegex(core.Refuse, "'Nobody' is not on your friends list"):
            self.friends("remove", "Nobody")
        with self.assertRaisesRegex(core.Refuse, r"friends add needs a friend's Java name: friends add NAME"):
            self.friends("add")
        with self.assertRaisesRegex(core.Refuse, r"friends list takes no name \(got 'x'\)"):
            self.friends("list", "x")
        self.assertFalse(self.ff.exists())

    def test_a_file_it_cannot_read_is_left_and_said(self):
        self.ff.parent.mkdir(parents=True)
        self.ff.write_bytes(b'{"schema": 2, "friends": []}\n')
        with self.assertRaisesRegex(core.Refuse, "is schema 2; this installer reads 1"):
            self.friends("add", "exampleplayer")
        self.assertEqual(self.ff.read_bytes(), b'{"schema": 2, "friends": []}\n')

    def test_no_network_for_list_and_remove(self):
        self.friends("list")
        with self.assertRaises(core.Refuse):
            self.friends("remove", "x")
        self.assertEqual(self.w.calls, [])


if __name__ == "__main__":
    unittest.main()
