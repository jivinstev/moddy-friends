"""Invitation format v1: encode, decode, every rule of docs/DECISIONS.md, fuzzed bad input."""
import base64, json, random, unittest

import helpers  # noqa: F401
from helpers import UUID
from moddy_friends import invite as V

GOOD = {"v": 1, "host": {"name": "ExamplePlayer", "uuid": UUID}, "mc": "1.21.8", "neo": "21.8.57",
        "bundle": "2026-12-02.1", "moddy": "1.0.17", "worlds": ["isle"]}


def raw(d):
    return base64.urlsafe_b64encode(json.dumps(d).encode("utf-8")).decode("ascii").rstrip("=")


def raw_text(t):
    return base64.urlsafe_b64encode(t.encode("utf-8")).decode("ascii").rstrip("=")


def mod(**kw):
    d = json.loads(json.dumps(GOOD))
    for k, v in kw.items():
        if v is KeyError:
            d.pop(k, None)
        else:
            d[k] = v
    return d


class Decode(unittest.TestCase):
    def refused(self, code, words=None):
        with self.assertRaises(V.BadInvite) as c:
            V.decode(code)
        if words:
            self.assertIn(words, str(c.exception))

    def test_the_documented_example_round_trips(self):
        code = raw(GOOD)
        self.assertEqual(V.decode(code), GOOD)
        self.assertEqual(V.decode(V.encode(GOOD)), GOOD)
        self.assertNotIn("=", V.encode(GOOD))

    def test_the_link_and_the_code_are_the_same_invitation(self):
        code = V.encode(GOOD)
        self.assertEqual(V.link(code), "https://www.moddythewishwatch.com/friends/join#i=" + code)
        self.assertEqual(V.decode(V.link(code)), GOOD)
        self.assertEqual(V.decode("  " + code + "\n"), GOOD)

    def test_unknown_fields_are_ignored(self):
        self.assertEqual(V.decode(raw(mod(colour="red", url="https://example.invalid"))), GOOD)

    def test_v_must_be_1_or_2(self):
        for v in (3, 0, "1", "2", 1.0, 2.0, True, None, [1]):
            self.refused(raw(mod(v=v)), "this invitation needs a newer installer")
        self.refused(raw(mod(v=KeyError)), "not an invitation")

    def test_host_name(self):
        for n in ("ab", "a" * 17, "has space", "naïve", "dash-name", "", None, 7):
            self.refused(raw(mod(host={"name": n, "uuid": UUID})), "Java Edition name")
        for n in ("abc", "A_b_9", "x" * 16):
            self.assertEqual(V.decode(raw(mod(host={"name": n, "uuid": UUID})))["host"]["name"], n)
        self.refused(raw(mod(host="ExamplePlayer")), "names no host")
        self.refused(raw(mod(host=KeyError)), "names no host")

    def test_host_uuid(self):
        for u in (UUID.upper(), UUID[:-1], UUID + "0", "01234567-89ab-cdef-0123-456789abcdef", "g" * 32, None):
            self.refused(raw(mod(host={"name": "abc", "uuid": u})), "Java account id")

    def test_neo(self):
        for n in ("21.8.57", "21.8.57-beta", "0.0.0", "26.3.0.117", "26.3.0.61-beta", "26.1.2.130"):
            self.assertEqual(V.decode(raw(mod(neo=n)))["neo"], n)
        for n in ("21.8", "21.8.57-alpha", "21.8.57beta", "v21.8.57", "21.8.57\n", "26.3.0.1.2", "26.3.0.", None, 21):
            self.refused(raw(mod(neo=n)), "NeoForge")

    def test_bundle_id(self):
        for b in ("2026-12-2.1", "2026-12-02", "2026-12-02.x", "../2026-12-02.1", "2026-12-02.1.json", None):
            self.refused(raw(mod(bundle=b)), "bundle id")

    def test_moddy(self):
        self.assertIsNone(V.decode(raw(mod(moddy=None, worlds=[])))["moddy"])
        for m in ("1.0", "1.0.17-pre", "v1.0.17", 1, "https://github.com/x"):
            self.refused(raw(mod(moddy=m)), "Moddy version")
        self.refused(raw(mod(moddy=KeyError)), "whether Moddy")

    def test_worlds(self):
        self.assertEqual(V.decode(raw(mod(worlds=["arena", "isle"])))["worlds"], ["isle", "arena"])
        self.assertEqual(V.decode(raw(mod(worlds=KeyError)))["worlds"], [])
        self.refused(raw(mod(worlds=["isle", "isle"])), "twice")
        self.refused(raw(mod(worlds=["moon"])), "does not know")
        self.refused(raw(mod(worlds="isle")), "list")
        self.refused(raw(mod(worlds=[1])), "list")
        self.refused(raw(mod(moddy=None, worlds=["isle"])), "without Moddy")

    def test_mc_is_a_version(self):
        for m in ("", "1", "1.21.8; rm -rf /", "../../etc", None, 1.21):
            self.refused(raw(mod(mc=m)), "Minecraft version")

    def test_length_limit(self):
        long = raw(mod(padding="x" * 900))
        self.assertGreater(len(long), V.MAX_CODE_V1)
        self.refused(long, "at most 1024")
        ok = raw(mod(padding="x" * 500))
        self.assertLessEqual(len(ok), V.MAX_CODE_V1)
        V.decode(ok)
        two = mod(v=2, mods=["AAAAAAAA"])
        self.assertEqual(V.decode(raw({**two, "padding": "x" * 5000}))["mods"], ["AAAAAAAA"])   # v2: up to 8192
        huge = raw({**two, "padding": "x" * 6200})
        self.assertGreater(len(huge), V.MAX_CODE)
        self.refused(huge, "at most 8192")

    def test_not_json_not_object_not_utf8(self):
        self.refused(raw_text("[1, 2]"), "not an invitation")
        self.refused(raw_text("nope"), "does not decode")
        self.refused(base64.urlsafe_b64encode(b"\xff\xfe{}").decode().rstrip("="), "does not decode")
        self.refused("", "no invitation")
        self.refused("abc!def", "characters")
        self.refused("a", "cut short")
        self.refused("abcde", "cut short")

    def test_duplicate_keys_are_refused(self):
        self.refused(raw_text('{"v":1,"v":1}'), "twice")

    def test_encode_refuses_what_decode_refuses(self):
        with self.assertRaises(V.BadInvite):
            V.encode(mod(neo="26.3.0.117.1"))

    def test_fuzz_never_crashes(self):
        rnd = random.Random(1234)
        good = V.encode(GOOD)
        alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_=+/#%!. \n"
        for _ in range(3000):
            kind = rnd.randrange(4)
            if kind == 0:
                s = "".join(rnd.choice(alphabet) for _ in range(rnd.randrange(0, 1200)))
            elif kind == 1:
                s = list(good)
                for _ in range(rnd.randrange(1, 6)):
                    s[rnd.randrange(len(s))] = rnd.choice(alphabet)
                s = "".join(s)
            elif kind == 2:
                s = good[:rnd.randrange(len(good))]
            else:
                blob = bytes(rnd.randrange(256) for _ in range(rnd.randrange(0, 300)))
                s = base64.urlsafe_b64encode(blob).decode().rstrip("=")
            try:
                d = V.decode(s)
            except V.BadInvite:
                continue
            # anything accepted is a complete, checked invitation
            self.assertEqual(V.decode(V.encode(d)), d)

    def test_fuzz_json_values(self):
        rnd = random.Random(99)
        values = [None, True, False, 0, 1, -1, 2.5, "", "x", "1.21.8", [], {}, ["isle"], {"name": "abc"}, "a" * 300]
        for _ in range(2000):
            d = mod()
            for _ in range(rnd.randrange(1, 4)):
                k = rnd.choice(["v", "host", "mc", "neo", "bundle", "moddy", "worlds"])
                d[k] = rnd.choice(values)
            try:
                V.decode(raw(d))
            except V.BadInvite:
                pass


FIXTURES = helpers.ROOT / "tests" / "fixtures" / "invites.json"


class SharedFixtures(unittest.TestCase):
    """tests/fixtures/invites.json: the codes both installers must answer the same (InviteTest.java reads it too)."""

    def test_every_case(self):
        cases = json.loads(FIXTURES.read_text(encoding="utf-8"))["cases"]
        self.assertGreaterEqual(len(cases), 15)
        for c in cases:
            with self.subTest(c["name"]):
                if "refused" in c:
                    with self.assertRaises(V.BadInvite) as e:
                        V.decode(c["code"])
                    self.assertIn(c["refused"], str(e.exception))
                else:
                    self.assertEqual(V.decode(c["code"]), c["decoded"])
                    if c["canonical"]:
                        self.assertEqual(V.encode(c["decoded"]), c["code"])

    def test_v2_round_trips_and_a_host_without_mods_gets_v1(self):
        inv = V.decode(V.encode({**GOOD, "mods": ["AANobbMI", "hmsBwSPX"]}))
        self.assertEqual((inv["v"], inv["mods"]), (2, ["AANobbMI", "hmsBwSPX"]))
        self.assertEqual(V.decode(V.encode({**GOOD, "mods": []})), GOOD)
        with self.assertRaises(V.BadInvite):
            V.encode({**GOOD, "mods": ["hmsBwSPX", "AANobbMI"]})          # the encoder refuses what decode refuses

    def test_the_largest_v2_code_fits(self):
        ids = [f"{n:08d}" for n in range(V.MAX_MODS)]
        code = V.encode({**GOOD, "host": {"name": "x" * 16, "uuid": UUID}, "worlds": ["isle", "arena"], "mods": ids})
        self.assertLess(len(code), V.MAX_CODE)


class AgainstBundle(helpers.Case):
    def inv(self, **over):
        return V.decode(self.code(**over))

    def test_a_good_invitation_passes(self):
        V.check_against_bundle(self.inv(), self.w.bundle)
        V.check_against_bundle(self.inv(moddy="1.0.16"), self.w.bundle)       # the pinned pre-release
        V.check_against_bundle(self.inv(worlds=["isle"]), self.w.bundle)
        V.check_against_bundle(self.inv(mc="1.21.1", neo="21.1.268", moddy=None), self.w.bundle)
        V.check_against_bundle(self.inv(mc="26.3", neo="26.3.0.117"), self.w.bundle)

    def test_mc_must_be_in_the_bundle(self):
        with self.assertRaisesRegex(V.BadInvite, "Minecraft 1.21.4 is not supported: not in this bundle"):
            V.check_against_bundle(self.inv(mc="1.21.4", neo="21.4.161"), self.w.bundle)

    def test_an_unsupported_version_gives_the_bundles_reason(self):
        with self.assertRaisesRegex(V.BadInvite, r"Minecraft 1\.21\.9 is not supported: no AutoModpack 5\.0\.0-rc\.7 build "
                                                 r"for NeoForge 1\.21\.9\. Bundle 2026-12-02\.1 covers 1\.21\.1, 1\.21\.8, 26\.3"):
            V.check_against_bundle(self.inv(mc="1.21.9", neo="21.9.16"), self.w.bundle)
        with self.assertRaisesRegex(V.BadInvite, r"1\.21\.3 is not supported: no e4all build for NeoForge; no AutoModpack"):
            V.check_against_bundle(self.inv(mc="1.21.3", neo="21.3.95"), self.w.bundle)

    def test_why_unsupported(self):
        b = self.w.bundle
        self.assertEqual(V.why_unsupported(b, "1.21.9"), "no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.9")
        self.assertEqual(V.why_unsupported(b, "1.21.3"),
                         "no e4all build for NeoForge; no AutoModpack 5.0.0-rc.7 build for NeoForge 1.21.3")
        self.assertEqual(V.why_unsupported(b, "1.20.1"), "Minecraft before 1.21.1 is not supported")
        self.assertIn("not in this bundle", V.why_unsupported(b, "27.1"))
        self.assertIn("not in this bundle", V.why_unsupported({**b, "unsupported": None}, "1.21.9"))   # an older bundle

    def test_neo_must_be_the_bundles(self):
        with self.assertRaisesRegex(V.BadInvite, "pins NeoForge 21.8.57"):
            V.check_against_bundle(self.inv(neo="21.8.50"), self.w.bundle)

    def test_moddy_must_be_a_pinned_release(self):
        with self.assertRaisesRegex(V.BadInvite, "Moddy 1.0.12"):
            V.check_against_bundle(self.inv(moddy="1.0.12"), self.w.bundle)
        with self.assertRaisesRegex(V.BadInvite, "Moddy 1.0.9"):
            V.check_against_bundle(self.inv(mc="1.21.1", neo="21.1.268"), self.w.bundle)

    def test_worlds_must_be_pinned(self):
        with self.assertRaisesRegex(V.BadInvite, "arena"):
            V.check_against_bundle(self.inv(worlds=["arena"]), self.w.bundle)

    def test_a_world_needing_a_newer_moddy_is_refused(self):
        # bundle 2026-12-02.1 pins, for 1.21.8, Moddy 1.0.9 (full release) and Moddy Worlds built against 1.0.12, whose
        # jars declare moddingfromamod [1.0.12,): NeoForge refuses to start the game with Moddy 1.0.9 (e2e stage 1)
        self.w.bundle["versions"]["1.21.8"]["worlds"]["isle"]["release"]["requires_core"] = "1.0.12"
        with self.assertRaisesRegex(V.BadInvite, "needs Moddy 1.0.12 or newer, and this invitation has Moddy 1.0.9"):
            V.check_against_bundle(self.inv(worlds=["isle"]), self.w.bundle)
        V.check_against_bundle(self.inv(moddy="1.0.16", worlds=["isle"]), self.w.bundle)   # newer is fine
        V.check_against_bundle(self.inv(), self.w.bundle)                                   # no world: no rule
        self.w.bundle["versions"]["1.21.8"]["worlds"]["isle"]["release"]["requires_core"] = "1.0.9"
        V.check_against_bundle(self.inv(worlds=["isle"]), self.w.bundle)                    # equal is fine


if __name__ == "__main__":
    unittest.main()
