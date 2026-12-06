"""The friends end-to-end harness's own pieces, with no Minecraft (tests/e2e/friends/): the session stand-in, tier 2's
credentials (read, masked, never printed, mode 600), the argument file, the negative control's patch, the harness's
switches. The harness itself runs real games and is not run here.

Every fake token is assembled at run time, so this file is not itself something the secret scan would report.
"""
import contextlib
import io
import json
import os
import pathlib
import stat
import sys
import tempfile
import unittest
import urllib.error
import urllib.request
import uuid

ROOT = pathlib.Path(__file__).resolve().parent.parent
E2E = ROOT / "tests" / "e2e" / "friends"
for p in (ROOT, ROOT / "lobby", E2E):
    if str(p) not in sys.path:
        sys.path.insert(0, str(p))

import credentials as CR  # noqa: E402
import standin as SI  # noqa: E402

POSIX = os.name != "nt"  # compat-ok: the mode-600 rule is POSIX-only


def fake_token(n):
    return "eyJ" + "hbGciOi" + "FAKE" + "x" * 20 + str(n)


def write_creds(d, role, name, uid, token, mode=0o600):
    p = pathlib.Path(d) / f"{role}.json"
    p.write_text(json.dumps({"name": name, "uuid": uid, "access_token": token}), encoding="utf-8")
    if POSIX:
        os.chmod(str(p), mode)
    return p


class StandinTest(unittest.TestCase):
    def test_real_players_get_stable_v4_uuids(self):
        u = SI.real_uuid("TestFriend")
        self.assertEqual(u, SI.real_uuid("testfriend"))
        self.assertEqual(uuid.UUID(hex=u).version, 4)
        self.assertNotEqual(u, SI.real_uuid("TestHost"))

    def test_made_up_names_get_the_offline_v3_uuid(self):
        u = SI.offline_uuid("MadeUp")
        self.assertEqual(uuid.UUID(hex=u).version, 3)
        # the uuid an offline game gives the name (Java's UUID.nameUUIDFromBytes("OfflinePlayer:MadeUp"))
        import hashlib
        h = bytearray(hashlib.md5(b"OfflinePlayer:MadeUp").digest())
        h[6] = (h[6] & 0x0F) | 0x30
        h[8] = (h[8] & 0x3F) | 0x80
        self.assertEqual(u, bytes(h).hex())

    def test_join_then_has_joined_over_http(self):
        srv, acc = SI.serve(["TestFriend"], port=0)
        base = "http://127.0.0.1:%d" % srv.server_address[1]
        try:
            uid = SI.real_uuid("TestFriend")

            def get(path):
                try:
                    with urllib.request.urlopen(base + path, timeout=5) as r:
                        return r.status, r.read()
                except urllib.error.HTTPError as e:
                    return e.code, b""

            self.assertEqual(get("/session/minecraft/hasJoined?username=TestFriend&serverId=abc")[0], 204)
            body = json.dumps({"accessToken": "0", "selectedProfile": uid, "serverId": "abc"}).encode("utf-8")
            req = urllib.request.Request(base + "/session/minecraft/join", data=body, method="POST",
                                         headers={"Content-Type": "application/json"})
            self.assertEqual(urllib.request.urlopen(req, timeout=5).status, 204)
            code, raw = get("/session/minecraft/hasJoined?username=TestFriend&serverId=abc")
            self.assertEqual(code, 200)
            self.assertEqual(json.loads(raw)["id"], uid)
            # used once, like Mojang's
            self.assertEqual(get("/session/minecraft/hasJoined?username=TestFriend&serverId=abc")[0], 204)
            # the installer's and the game's name lookups
            self.assertEqual(json.loads(get("/users/profiles/minecraft/testfriend")[1]),
                             {"id": uid, "name": "TestFriend"})
            self.assertEqual(get("/users/profiles/minecraft/MadeUp")[0], 404)
            self.assertEqual(json.loads(get("/minecraft/profile/lookup/name/TestFriend")[1])["id"], uid)
            # a Microsoft account's game at start: multiplayer allowed
            attrs = json.loads(get("/player/attributes")[1])
            self.assertTrue(attrs["privileges"]["multiplayerServer"]["enabled"])
            # authlib 10's discovery: every endpoint the games use, on this stand-in, each answering
            d = json.loads(get("/discovery")[1])
            self.assertNotEqual(d["environment"], "offline")
            ep = {(svc, k): v["uri"] for svc, e in d["discovery"].items() if isinstance(e, dict)
                  for k, v in e.get("endpoints", {}).items()}
            for key in (("session", "join"), ("session", "verify"), ("session", "getProfileById"),
                        ("profiles", "getByName"), ("profiles", "getManyByName"), ("player", "getAttributes"),
                        ("authentication", "getPublicKeys")):
                self.assertTrue(ep[key].startswith(base + "/"), key)
            self.assertEqual(get(ep[("profiles", "getByName")].replace("{name}", "TestFriend")[len(base):])[0], 200)
            self.assertEqual(get(ep[("authentication", "getPublicKeys")][len(base):])[0], 200)
        finally:
            srv.shutdown()
            srv.server_close()

    def test_join_expires(self):
        now = [1000.0]
        acc = SI.Accounts(["TestFriend"], clock=lambda: now[0])
        acc.join(SI.real_uuid("TestFriend"), "s")
        now[0] += SI.JOIN_TTL + 1
        self.assertIsNone(acc.has_joined("TestFriend", "s"))

    def test_another_profile_cannot_answer_for_a_name(self):
        acc = SI.Accounts(["TestFriend", "TestHost"])
        acc.join(SI.real_uuid("TestHost"), "s")
        self.assertIsNone(acc.has_joined("TestFriend", "s"))


class CredentialsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = pathlib.Path(self.tmp.name)
        self.tokens = {"host": fake_token(1), "friend": fake_token(2)}
        write_creds(self.d, "host", "TierTwoHost", "a" * 32, self.tokens["host"])
        write_creds(self.d, "friend", "TierTwoFriend", "b" * 32, self.tokens["friend"])

    def tearDown(self):
        self.tmp.cleanup()

    def test_read_masks_every_token_first_and_never_prints_one(self):
        masked = []
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            got = CR.read(self.d, mask=masked.append)
            print(got["host"], repr(got["friend"]), got)
        self.assertEqual(sorted(masked), sorted(self.tokens.values()))
        self.assertEqual(got["host"].name, "TierTwoHost")
        self.assertEqual(got["friend"].token(), self.tokens["friend"])
        for t in self.tokens.values():
            self.assertNotIn(t, out.getvalue() + err.getvalue())

    def test_github_mask_only_on_actions(self):
        s = io.StringIO()
        old = os.environ.pop("GITHUB_ACTIONS", None)
        try:
            CR.github_mask(self.tokens["host"], stream=s)
            self.assertEqual(s.getvalue(), "")
            os.environ["GITHUB_ACTIONS"] = "true"
            CR.github_mask(self.tokens["host"], stream=s)
            self.assertEqual(s.getvalue(), "::add-mask::" + self.tokens["host"] + "\n")
        finally:
            os.environ.pop("GITHUB_ACTIONS", None)
            if old is not None:
                os.environ["GITHUB_ACTIONS"] = old

    @unittest.skipUnless(POSIX, "file modes are POSIX")
    def test_a_file_others_can_read_is_refused_without_its_token(self):
        write_creds(self.d, "friend", "TierTwoFriend", "b" * 32, self.tokens["friend"], mode=0o644)
        with self.assertRaises(CR.BadCredentials) as cm:
            CR.read(self.d, mask=lambda t: None)
        self.assertIn("600", str(cm.exception))
        self.assertNotIn(self.tokens["friend"], str(cm.exception))

    def test_bad_files_are_refused_without_their_token(self):
        for doc in ({"name": "x y", "uuid": "b" * 32}, {"name": "Ok_Name", "uuid": "nothex"}):
            write_creds(self.d, "friend", doc["name"], doc["uuid"], self.tokens["friend"])
            with self.assertRaises(CR.BadCredentials) as cm:
                CR.read(self.d, mask=lambda t: None)
            self.assertNotIn(self.tokens["friend"], str(cm.exception))
        (self.d / "friend.json").unlink()
        with self.assertRaises(CR.BadCredentials):
            CR.read(self.d, mask=lambda t: None)

    def test_argfile_is_private_and_command_lines_are_redacted(self):
        tok = self.tokens["host"]
        args = ["cpw.mods.bootstraplauncher.BootstrapLauncher", "--username", "TierTwoHost", "--accessToken", tok]
        p = CR.write_argfile(self.d / "a" / "host.args", args)
        if POSIX:
            self.assertEqual(stat.S_IMODE(p.stat().st_mode), 0o600)
        self.assertIn(tok, p.read_text(encoding="utf-8"))
        CR.delete_argfile(p)
        self.assertFalse(p.exists())
        CR.delete_argfile(p)          # twice is fine
        red = " ".join(CR.redact(["java", "@x"] + args, [tok]))
        self.assertNotIn(tok, red)
        self.assertIn("--accessToken ***", red)


class HarnessSwitchesTest(unittest.TestCase):
    def setUp(self):
        import harness as H
        self.H = H

    def args(self, *a):
        return self.H.make_parser().parse_args(list(a))

    def test_tier_1_is_the_default(self):
        a = self.args()
        self.assertEqual((a.session, a.lobby, a.path), ("stub", "local", "relay"))
        self.assertIsNone(self.H.check_args(a))

    def test_publish_has_no_game_mode_from_26_3(self):
        def cmd(mc):
            return self.H.publish_command(type("Ctx", (), {"a": self.args("--mc", mc)})())
        self.assertEqual(cmd("1.21.8"), "publish true survival 25565")
        self.assertEqual(cmd("26.2"), "publish true survival 25565")
        self.assertEqual(cmd("26.3"), "publish true 25565")

    def test_a_red_run_prints_its_logs_scrubbed(self):
        tok = fake_token(7)
        jwt = "eyJ" + "a" * 12 + "." + "b" * 12 + "." + "c" * 6
        with tempfile.TemporaryDirectory() as t:
            out = pathlib.Path(t)
            (out / "host-1").mkdir()
            (out / "host-1" / "latest.log").write_text("\n".join(f"line {i}" for i in range(400))
                                                       + f"\n--accessToken {tok}\nAuthorization: Bearer {jwt}\n"
                                                       "joined x.e4mc.link#amp1=0123456789abcdef\n", encoding="utf-8")
            (out / "standin.log").write_text("POST /session/minecraft/join 204\n", encoding="utf-8")
            ctx = type("Ctx", (), {"out": out, "secrets": [tok]})()
            tails = dict(self.H.log_tails(ctx))
            self.assertEqual(sorted(tails), ["host-1/latest.log", "standin.log"])
            host = tails["host-1/latest.log"]
            self.assertEqual(len(host.splitlines()), self.H.TAIL_LINES)
            self.assertNotIn("line 99\n", host)
            for leak in (tok, jwt, "0123456789abcdef"):
                self.assertNotIn(leak, host)
            summ = out / "summary.txt"
            buf = io.StringIO()
            old = os.environ.get("GITHUB_STEP_SUMMARY")
            os.environ["GITHUB_STEP_SUMMARY"] = str(summ)
            try:
                with contextlib.redirect_stdout(buf):
                    self.H.print_log_tails(ctx)
            finally:
                if old is None:
                    del os.environ["GITHUB_STEP_SUMMARY"]
                else:
                    os.environ["GITHUB_STEP_SUMMARY"] = old
            self.assertIn("===== BEGIN host-1/latest.log", buf.getvalue())
            self.assertIn("===== END standin.log =====", buf.getvalue())
            self.assertIn("standin.log", summ.read_text(encoding="utf-8"))
            self.assertNotIn(tok, buf.getvalue() + summ.read_text(encoding="utf-8"))

    def test_the_stand_in_is_every_host_authlib_reads(self):
        ctx = self.H.Ctx.__new__(self.H.Ctx)
        ctx.standin_url, ctx.lobby_url = "http://127.0.0.1:1", None
        p = ctx.game_props()
        # authlib 7+ ignores all of these unless services, session and profiles are all set
        for k in ("services", "session", "profiles", "account", "auth"):
            self.assertEqual(p[f"minecraft.api.{k}.host"], "http://127.0.0.1:1")
        self.assertEqual(p["minecraft.api.discovery.host"], "http://127.0.0.1:1/discovery")

    def test_tier_2_needs_credentials_and_the_real_lobby(self):
        self.assertIn("--credentials", self.H.check_args(self.args("--session", "real", "--lobby", "prod")))
        self.assertIn("--lobby prod", self.H.check_args(self.args("--session", "real", "--credentials", "d")))
        self.assertIsNone(self.H.check_args(self.args("--session", "real", "--lobby", "prod", "--credentials", "d")))
        self.assertIsNotNone(self.H.check_args(self.args("--credentials", "d")))
        self.assertIsNotNone(self.H.check_args(self.args("--lobby", "prod")))

    def test_the_negative_control_patch_turns_the_join_rule_off(self):
        src = ROOT / "mod/src/main/java/moddyfriends/mod/core/JoinRule.java"
        with tempfile.TemporaryDirectory() as t:
            p = pathlib.Path(t) / "JoinRule.java"
            p.write_text(src.read_text(encoding="utf-8"), encoding="utf-8")
            self.H.patch_join_rule(p)
            s = p.read_text(encoding="utf-8")
            self.assertIn("if (true) return Verdict.ADMIT;", s)
            self.assertNotIn("if (isHost) return Verdict.ADMIT;", s)
            with self.assertRaises(SystemExit):        # the anchor is gone: a second patch refuses
                self.H.patch_join_rule(p)

    def test_checks_record_skip_and_fail(self):
        with tempfile.TemporaryDirectory() as t:
            c = self.H.Checks(pathlib.Path(t))
            with contextlib.redirect_stdout(io.StringIO()):
                c.add("a", "A", True)
                c.add("b", "B", False, skip="needs the relay")
                c.add("c", "C", False, "it broke")
            self.assertEqual([r["verdict"] for r in c.rows], ["PASS", "SKIP", "FAIL"])
            self.assertEqual([r["id"] for r in c.failed()], ["c"])

    def test_a_known_issue_is_recorded_as_known_on_its_version_only(self):
        with tempfile.TemporaryDirectory() as t:
            with contextlib.redirect_stdout(io.StringIO()):
                old = self.H.Checks(pathlib.Path(t), "1.21.4")
                old.add("join.refused-message-shown", "T", False, "saw Disconnected")
                new = self.H.Checks(pathlib.Path(t), "1.21.8")
                new.add("join.refused-message-shown", "T", False, "saw Disconnected")
            self.assertEqual(old.rows[0]["verdict"], "KNOWN")
            self.assertIn("#34", old.rows[0]["detail"])
            self.assertEqual(old.failed(), [])
            self.assertEqual(new.rows[0]["verdict"], "FAIL")

    def test_the_smoke_is_a_relay_run_and_never_a_control(self):
        self.assertIsNone(self.H.check_args(self.args("--smoke")))
        self.assertIsNotNone(self.H.check_args(self.args("--smoke", "--break", "join-rule")))
        self.assertIsNotNone(self.H.check_args(self.args("--smoke", "--path", "lan")))

    def test_the_smoke_host_adds_the_friend_by_name_and_has_no_next_session(self):
        acc = {"friend": {"name": "TestFriend", "uuid": "0" * 32}}

        def script(*a):
            ctx = type("Ctx", (), {"a": self.args(*a)})()
            return self.H.host_script_a(ctx, acc)
        smoke, full = script("--smoke"), script()
        for line in ("@shot pause-menu", "@expect screen FriendsScreen within 90s", '@type "TestFriend"',
                     '@click button "Add friend"'):
            self.assertIn(line, smoke)
            self.assertNotIn(line, full)
        self.assertNotIn("e4all restart", smoke)
        self.assertIn("e4all restart", full)

    def test_the_friends_button_is_clicked_where_the_gui_scale_puts_it(self):
        # not by its label: from 26.2 the game's own pause menu has a "Friends" button, and before #36 ours was one too
        self.assertNotIn('@click button "Friends"', self.H.host_script_a(
            type("Ctx", (), {"a": self.args("--smoke")})(), {"friend": {"name": "TestFriend", "uuid": "0" * 32}}))
        self.assertEqual(self.H.gui_scale(854, 480), 2)
        self.assertEqual(self.H.gui_scale(1280, 720), 3)
        self.assertEqual(self.H.gui_scale(639, 479), 1)
        self.assertEqual(self.H.window_point(854, 480, self.H.FRIENDS_BUTTON_GUI), (122, 32))

    def test_automodpacks_review_screen_is_read_off_its_pixels(self):
        # the colours measured on 26.2 frames of AutoModpack 5.0.0-rc.7's review screen (x, y -> r, g, b)
        H = self.H
        risk = {(760, 563): (44, 44, 44), (237, 517): (6, 6, 6), (253, 517): (44, 44, 44), (237, 443): (6, 6, 6),
                (253, 443): (44, 44, 44)}           # a "not found" file: Download disabled until the risk box is ticked
        plain = {(760, 563): (111, 111, 111), (237, 517): (6, 6, 6), (253, 517): (44, 44, 44), (237, 443): (4, 9, 7),
                 (253, 443): (5, 9, 7)}             # every file found: Download live, no risk box
        loading = {(760, 563): (240, 50, 60), (237, 517): (240, 50, 60), (253, 517): (255, 255, 255)}
        ticked = dict(risk)
        ticked[(760, 563)] = (111, 111, 111)
        px = lambda frame: (lambda png, x, y: frame.get((x, y)))
        self.assertEqual(H.amp_review_layout("f", px(risk)), "risk")
        self.assertEqual(H.amp_review_layout("f", px(plain)), "plain")
        self.assertIsNone(H.amp_review_layout("f", px(loading)))
        self.assertIsNone(H.amp_review_layout("f", px({})))
        self.assertFalse(H.download_live("f", px(risk)))
        self.assertTrue(H.download_live("f", px(plain)))
        self.assertTrue(H.download_live("f", px(ticked)))
        update = {(760, 563): (111, 111, 111), (237, 517): (16, 13, 9), (253, 517): (15, 13, 9),  # "Review update"
                  (430, 563): (117, 117, 117), (533, 563): (16, 16, 9)}
        wait = {(760, 563): (112, 112, 112), (237, 517): (16, 13, 9), (253, 517): (15, 13, 9),    # "Preparing update"
                (430, 563): (50, 49, 34), (533, 563): (115, 115, 115)}
        self.assertFalse(H.amp_update_layout("f", px(wait)))
        self.assertTrue(H.amp_update_layout("f", px(update)))
        self.assertIsNone(H.amp_review_layout("f", px(update)))
        for frame in (risk, plain, ticked, loading, {}):
            self.assertFalse(H.amp_update_layout("f", px(frame)))

    def test_the_risk_box_is_ticked_after_the_countdown_and_checked_on_a_frame(self):
        H = self.H
        clicks, frames = [], iter([False, True])
        guest = type("G", (), {"click": lambda self, x, y: clicks.append((x, y)),
                               "shot": lambda self, name: name})()
        sleep, live = H.time.sleep, H.download_live
        H.time.sleep, H.download_live = (lambda s: None), (lambda png: next(frames))
        try:
            ok, frame = H.tick_risk_box(guest, "first-1")
        finally:
            H.time.sleep, H.download_live = sleep, live
        # the first click did not take (Download still disabled): tried once more, and never a third time
        self.assertTrue(ok)
        self.assertEqual(clicks, [H.AMP_RISK_BOX, H.AMP_RISK_BOX])
        self.assertEqual(frame, "first-1-amp-risk-ticked-2")

    def test_host_mod_reads_mod_ids_and_finds_copies(self):
        H = self.H
        toml = ('modLoader="javafml"\n[[mods]]\nmodId="examplemod"\nversion="1"\n[[mixins]]\nconfig="x.json"\n'
                '[[dependencies.examplemod]]\nmodId="neoforge"\ntype="required"\n[[mods]]\n  modId = \'second\'\n')
        self.assertEqual(H.mods_toml_ids(toml), ["examplemod", "second"])
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            jar = d / "example.jar"
            import zipfile
            with zipfile.ZipFile(jar, "w") as z:
                z.writestr("META-INF/neoforge.mods.toml", toml)
            self.assertEqual(H.jar_mod_ids(jar), ["examplemod", "second"])
            (d / "game/mods").mkdir(parents=True)
            (d / "game/store/ab").mkdir(parents=True)
            (d / "game/store/ab/cdef").write_bytes(jar.read_bytes())       # AutoModpack's own name for it
            (d / "game/mods/other.jar").write_bytes(b"x" * jar.stat().st_size)
            self.assertEqual(H.copies_of(d / "game", H.sha256(jar), jar.stat().st_size), ["store/ab/cdef"])

    def test_host_mod_is_a_run_of_its_own(self):
        with tempfile.TemporaryDirectory() as d:
            jar = pathlib.Path(d) / "example.jar"
            jar.write_bytes(b"PK")
            self.assertIsNone(self.H.check_args(self.args("--host-mod", str(jar))))
            self.assertIn("--host-mod", self.H.check_args(self.args("--host-mod", str(jar), "--smoke")))
            self.assertIn("no such file", self.H.check_args(self.args("--host-mod", str(jar) + ".missing")))
            # the carrier refuses a script whose @repeat count is outside 1-1000 (the run then never opens)
            ctx = type("Ctx", (), {"a": self.args("--host-mod", str(jar), "--no-voice")})()
            for part in (1, 2):
                text = self.H.host_mod_script(ctx, {"friend": {"name": "TestFriend"}}, part)
                counts = [int(n) for n in __import__("re").findall(r"@repeat (\d+)", text)]
                self.assertTrue(counts and all(1 <= n <= 1000 for n in counts), counts)
        import verdict as VD
        rows = [{"id": "hostmod.synced", "verdict": "PASS", "detail": ""}]
        self.assertEqual(VD.judge({"mode": "host-mod", "checks": rows}, "none")[0], 1)
        rows.append({"id": "hostmod.removed", "verdict": "PASS", "detail": ""})
        self.assertEqual(VD.judge({"mode": "host-mod", "checks": rows}, "none")[0], 0)

    def test_friend_bundle_installs_the_older_bundle_and_reads_versions(self):
        H = self.H
        self.assertIsNone(H.check_args(self.args("--friend-bundle", "x", "--with-moddy")))
        self.assertIn("--friend-bundle", H.check_args(self.args("--friend-bundle", "x", "--smoke")))
        self.assertIn("relay", H.check_args(self.args("--friend-bundle", "x", "--path", "lan")))
        rel = lambda v: {"release": {"version": v}}
        b = {"id": "2000-01-01.1", "versions": {"1.21.8": {"neoforge": "21.8.1", "moddy": rel("1.0.1"),
                                                         "worlds": {"isle": rel("0.1.0"), "arena": {"release": None}}}}}
        self.assertEqual(H.released_worlds(b, "1.21.8"), ["isle"])
        self.assertEqual(H.released_moddy(b, "1.21.8"), "1.0.1")
        host = {"name": "TestHost", "uuid": "414904f41b874ba0a666894a1ed94058"}
        inv = H.V.decode(H.self_invitation(host, b, "1.21.8", True))
        self.assertEqual((inv["bundle"], inv["moddy"], inv["worlds"]), ("2000-01-01.1", "1.0.1", ["isle"]))
        inv = H.V.decode(H.self_invitation(host, b, "1.21.8", False))
        self.assertEqual((inv["moddy"], inv["worlds"]), (None, []))
        log = ("\t\tmoddingfromamod-1.0.2+mc1.21.8.jar |Moddy |moddingfromamod |1.0.2 |Manifest: NOSIGNATURE\n"
               "\t\tx.jar |Isle |moddyisle |0.1.0 |Manifest: NOSIGNATURE\n")
        self.assertEqual(H.loaded_versions(log), {"moddingfromamod": ["1.0.2"], "moddyisle": ["0.1.0"]})
        with tempfile.TemporaryDirectory() as d:
            d = pathlib.Path(d)
            (d / "mods").mkdir()
            import zipfile
            with zipfile.ZipFile(d / "mods" / "moddyisle-0.1.0+mc1.21.8.jar", "w") as z:
                z.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="moddyisle"\nversion="0.1.0"\n')
            (d / "mods" / "other.jar").write_bytes(b"PK")
            self.assertEqual([(w, v) for w, _, v, _ in H.moddy_jars(d)], [("game/mods/moddyisle-0.1.0+mc1.21.8.jar", "0.1.0")])
            # F29: the versions the friend's own mods/ holds are what its game must load, joined or alone
            self.assertEqual(H.own_versions(d, H.moddy_jars(d)), {"moddyisle": ["0.1.0"]})
            # AutoModpack keeps a jar it took out of mods/ in its object store, named by sha1: found by its mod id
            (d / "xdg/objects/ab").mkdir(parents=True)
            (d / "xdg/objects/ab/cdef01").write_bytes((d / "mods" / "moddyisle-0.1.0+mc1.21.8.jar").read_bytes())
            (d / "xdg/objects/ab/other").write_bytes(b"PK not a zip")
            self.assertEqual([(w, v) for w, _, v, _ in H.moddy_jars(d / "mods", d / "xdg")],
                             [("game/moddyisle-0.1.0+mc1.21.8.jar", "0.1.0"), ("data/objects/ab/cdef01", "0.1.0")])
            # a jar AutoModpack keeps in its store, or one outside mods/, is not the friend's own
            self.assertEqual(H.own_versions(d / "mods", H.moddy_jars(d / "mods", d / "xdg")), {})
        import verdict as VD
        self.assertIn("friendbundle.no-risk-screen", VD.FRIEND_BUNDLE_CHECKS)
        self.assertIn("friendbundle.solo-versions", VD.FRIEND_BUNDLE_CHECKS)
        rows = [{"id": c, "verdict": "PASS", "detail": ""} for c in VD.FRIEND_BUNDLE_CHECKS[:-1]]
        self.assertEqual(VD.judge({"mode": "friend-bundle", "checks": rows}, "none")[0], 1)
        rows.append({"id": VD.FRIEND_BUNDLE_CHECKS[-1], "verdict": "PASS", "detail": ""})
        self.assertEqual(VD.judge({"mode": "friend-bundle", "checks": rows}, "none")[0], 0)

    def test_the_refusal_words_are_read_off_the_screen(self):
        self.assertTrue(self.H.REFUSED_WORDS.search("Failed to connect to the server You can't Join this game. Back"))
        self.assertTrue(self.H.REFUSED_WORDS.search("You cant join this game."))
        self.assertFalse(self.H.REFUSED_WORDS.search("Failed to connect to the server Disconnected Back to Server List"))
        # Tesseract's misreads of Minecraft's font (1.21.10, 2026-12-05) still count; a bare "Disconnected" never does
        self.assertTrue(self.H.says_refused("Failed to connect to the server You can't Jain this gare. @ Back to Server List"))
        self.assertTrue(self.H.says_refused("aT. Failed to connect to the server You can't join this game. Back"))
        for other in ("Failed to connect to the server Disconnected Back to Server List",
                      "Failed to connect to the server Connection refused Back to Server List",
                      "You can join this game now", "Saving world"):
            self.assertFalse(self.H.says_refused(other), other)
        import shutil
        if not (shutil.which("tesseract") and shutil.which("convert")):
            self.skipTest("no tesseract or ImageMagick")
        import subprocess
        with tempfile.TemporaryDirectory() as t:
            for words, refused in (("You can't join this game.", True), ("Disconnected", False)):
                png = pathlib.Path(t) / "shot.png"
                subprocess.run(["convert", "-size", "854x480", "xc:#202020", "-fill", "white", "-pointsize", "20",
                                "-gravity", "center", "-annotate", "+0+0", words, str(png)], check=True)
                text = self.H.screen_text(png)
                self.assertIsNotNone(text)
                self.assertEqual(self.H.says_refused(text), refused, text)
                self.assertFalse((pathlib.Path(t) / "shot.ocr.png").exists())

    def test_the_verdict_on_a_smoke_and_on_a_known_issue(self):
        import verdict as VD
        rows = [{"id": c, "verdict": "PASS", "detail": ""} for c in VD.SMOKE_CHECKS]
        self.assertEqual(VD.judge({"mode": "smoke", "checks": rows}, "none")[0], 0)
        self.assertEqual(VD.judge({"mode": "smoke", "checks": rows[1:]}, "none")[0], 1)
        rows[3] = dict(rows[3], verdict="KNOWN", detail="known issue #34")
        code, lines = VD.judge({"mode": "smoke", "checks": rows}, "none")
        self.assertEqual(code, 0)
        self.assertIn("#34", "\n".join(lines))

    def test_a_refusal_is_seen_in_either_host_line(self):
        a = ("[Server thread/INFO] [ServerLoginPacketListenerImpl/]: Disconnecting TestFriend (/[::1]:0): "
             "You can't join this game.\n[Server thread/INFO]: TestFriend (/[::1]:0) lost connection: Disconnected")
        b = "[Server thread/INFO]: TestFriend (/127.0.0.1:5) lost connection: You can't join this game."
        self.assertTrue(self.H.refused_in(a, "TestFriend"))
        self.assertTrue(self.H.refused_in(b, "TestFriend"))
        self.assertFalse(self.H.refused_in(a, "TestHost"))
        self.assertFalse(self.H.refused_in("TestFriend (/1.2.3.4:5) lost connection: Disconnected", "TestFriend"))
    def test_the_session_address_comes_from_e4alls_chat_line(self):
        log = ("[CHAT] [e4all] World hosted!\\nDomain: lint-cabbie.na.e4mc.link\\nPort: 25565\\n[Copy] [Stop]\n"
               "[e4all/]: connected to relay na.e4mc.link\n"
               "[CHAT] [e4all] World hosted!\\nDomain: subtitle-passport.ca.e4mc.link\\nPort: 25565\n"
               "[e4all/]: connected to relay ca.e4mc.link\n")
        self.assertEqual(self.H.session_domains(log), ["lint-cabbie.na.e4mc.link", "subtitle-passport.ca.e4mc.link"])

    def test_the_bundle_is_the_newest_that_lists_the_version_unless_named(self):
        with tempfile.TemporaryDirectory() as t:
            for bid, vs in (("2026-12-04.1", ["1.21.1", "1.21.8"]), ("2026-12-04.2", ["1.21.8"]),
                            ("2026-12-10.1", ["1.21.8"])):
                (pathlib.Path(t) / f"{bid}.json").write_text(
                    json.dumps({"id": bid, "versions": {v: {} for v in vs}}), encoding="utf-8")
            self.assertEqual(self.H.choose_bundle("1.21.8", folder=t)["id"], "2026-12-10.1")
            self.assertEqual(self.H.choose_bundle("1.21.1", folder=t)["id"], "2026-12-04.1")
            self.assertEqual(self.H.choose_bundle("1.21.8", "2026-12-04.1", folder=t)["id"], "2026-12-04.1")
            for mc, bid in (("1.21.1", "2026-12-04.2"), ("1.21.4", None), ("1.21.8", "2026-01-01.1")):
                with self.assertRaises(SystemExit):
                    self.H.choose_bundle(mc, bid, folder=t)

    def test_whether_the_bundle_installs_moddy_friends(self):
        # the schema's default for "enabled" is on: a pin with no key is installed
        b = {"mods": {"moddyfriends": {"name": "Moddy Friends"}}, "versions": {"1.21.8": {"mods": {"moddyfriends": {}}},
                                                                              "1.21.1": {"mods": {}}}}
        self.assertTrue(self.H.bundle_pins_moddyfriends(b, "1.21.8"))
        self.assertFalse(self.H.bundle_pins_moddyfriends(b, "1.21.1"))
        b["mods"]["moddyfriends"]["enabled"] = False
        self.assertFalse(self.H.bundle_pins_moddyfriends(b, "1.21.8"))
        self.assertFalse(self.H.bundle_pins_moddyfriends({"mods": {}, "versions": {"1.21.8": {"mods": {}}}}, "1.21.8"))
        real = self.H.choose_bundle("1.21.8", "2026-12-04.2")
        self.assertTrue(self.H.bundle_pins_moddyfriends(real, "1.21.8"))
        self.assertFalse(self.H.bundle_pins_moddyfriends(self.H.choose_bundle("1.21.1", "2026-12-04.1"), "1.21.1"))
        self.assertTrue(self.H.bundle_pins_moddyfriends(self.H.choose_bundle("1.21.1", "2026-12-05.3"), "1.21.1"))

    def test_a_carrier_is_pinned_for_the_ladders_versions(self):
        for mc in ("1.21.1", "1.21.4", "1.21.8", "1.21.11", "26.3"):
            self.assertRegex(self.H.CARRIER_SHA256[mc], r"^[0-9a-f]{64}$")
        self.assertEqual(len(set(self.H.CARRIER_SHA256.values())), len(self.H.CARRIER_SHA256))

    def test_the_carrier_is_pinned_for_every_version_the_workflow_offers(self):
        wf = (ROOT / ".github/workflows/e2e.yml").read_text(encoding="utf-8")
        import re
        m = re.search(r"default:\s*\"([0-9., ]+)\"", wf)
        self.assertTrue(m, "e2e.yml's versions input has a default")
        for v in (x.strip() for x in m.group(1).split(",") if x.strip()):
            self.assertIn(v, self.H.CARRIER_SHA256)


if __name__ == "__main__":
    unittest.main()
