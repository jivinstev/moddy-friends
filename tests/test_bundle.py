"""The bundle: the committed one validates, the schema refuses what it should, fetching finds the right file; and
tools/pin-bundle.py's choices, against a fake Modrinth, NeoForge maven and GitHub."""
import copy, hashlib, importlib.util, io, json, pathlib, unittest, urllib.error
from contextlib import redirect_stdout

import helpers
from moddy_friends import bundle as B

ROOT = helpers.ROOT


def load_tool(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), ROOT / "tools" / f"{name}.py")
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


PIN = load_tool("pin-bundle")


class Committed(unittest.TestCase):
    def test_every_committed_bundle_validates_and_is_canonical(self):
        ids = B.local_ids()
        self.assertTrue(ids, "no bundle committed in bundles/")
        for bid in ids:
            p = ROOT / "bundles" / f"{bid}.json"
            b = B.load_local(bid)
            self.assertEqual(p.read_text(encoding="utf-8"), B.dumps(b), f"{p} is not in the canonical form")
            self.assertIn("1.21.8", b["versions"])
            self.assertFalse(b["mods"]["automodpack"]["enabled"])
            for mc, v in b["versions"].items():
                self.assertNotIn("automodpack", v["mods"])


class Schema(helpers.Case):
    def bad(self, change, words):
        b = copy.deepcopy(self.w.bundle)
        change(b)
        with self.assertRaises(B.BadBundle) as c:
            B.validate(b)
        self.assertIn(words, str(c.exception))

    def test_the_fixture_validates(self):
        B.validate(copy.deepcopy(self.w.bundle))

    def test_refusals(self):
        v = lambda b: b["versions"]["1.21.8"]
        self.bad(lambda b: b.update(schema=2), "schema")
        self.bad(lambda b: b.update(id="2026-12-02"), "id")
        self.bad(lambda b: v(b)["mods"]["essential"].update(url="https://example.invalid/e.jar"), "cdn.modrinth.com")
        self.bad(lambda b: v(b)["mods"]["essential"].update(sha512="ab"), "sha512")
        self.bad(lambda b: v(b)["mods"]["essential"].update(channel="alpha"), "channel")
        self.bad(lambda b: v(b)["mods"]["essential"].update(filename="../x.jar"), "filename")
        self.bad(lambda b: v(b)["mods"].pop("voicechat"), "no pin for voicechat")
        self.bad(lambda b: v(b)["mods"].update(automodpack=v(b)["mods"]["essential"]), "disabled slot")
        self.bad(lambda b: b["mods"]["essential"].update(enabled=False), "missing or disabled")
        self.bad(lambda b: b["repositories"].update(moddy="someone/else"), "trusts")
        self.bad(lambda b: v(b)["moddy"]["release"].update(url=v(b)["moddy"]["release"]["url"].replace(
            "jivinstev/ModdyTheWishWatch", "jivinstev/Moddy-Worlds")), "release asset")
        self.bad(lambda b: v(b)["moddy"]["release"].update(asset="other.jar"), "tag and asset")
        self.bad(lambda b: v(b)["moddy"]["release"].update(sha256="0" * 63), "sha256")
        self.bad(lambda b: v(b)["moddy"].pop("prerelease"), "release and prerelease")
        self.bad(lambda b: v(b)["worlds"].update(moon={"release": None, "prerelease": None}), "unknown world")
        self.bad(lambda b: v(b).update(neoforge="latest"), "NeoForge")

    def test_dumps_is_deterministic(self):
        self.assertEqual(B.dumps(self.w.bundle), B.dumps(json.loads(B.dumps(self.w.bundle))))

    def test_fetch_local_then_release(self):
        self.assertEqual(B.fetch("2026-12-02.1", self.w, self.w.bundle_dir)["id"], "2026-12-02.1")
        with self.assertRaisesRegex(B.BadBundle, "not a bundle id"):
            B.fetch("../../etc/passwd", self.w, self.w.bundle_dir)
        other = copy.deepcopy(self.w.bundle)
        other["id"] = "2026-12-03.1"
        url = f"https://github.com/{B.FRIENDS_REPO}/releases/download/friends-v1/bundle-2026-12-03.1.json"
        self.w.blobs[url] = B.dumps(other).encode("utf-8")
        self.w.github_releases = lambda repo: [{"tag_name": "friends-v1", "assets": [
            {"name": "bundle-2026-12-03.1.json", "browser_download_url": url}]}]
        self.assertEqual(B.fetch("2026-12-03.1", self.w, self.w.bundle_dir)["id"], "2026-12-03.1")
        with self.assertRaisesRegex(B.BadBundle, "not published"):
            B.fetch("2026-12-04.1", self.w, self.w.bundle_dir)

    def test_a_release_asset_must_say_its_own_id(self):
        url = f"https://github.com/{B.FRIENDS_REPO}/releases/download/friends-v1/bundle-2026-12-03.1.json"
        self.w.blobs[url] = B.dumps(self.w.bundle).encode("utf-8")       # says 2026-12-02.1
        self.w.github_releases = lambda repo: [{"tag_name": "friends-v1", "assets": [
            {"name": "bundle-2026-12-03.1.json", "browser_download_url": url}]}]
        with self.assertRaisesRegex(B.BadBundle, "asked for 2026-12-03.1"):
            B.fetch("2026-12-03.1", self.w, self.w.bundle_dir)


# ── tools/pin-bundle.py against fakes ─────────────────────────────────────────────────────────────────────────────
def mr_version(slug, vid, num, mc_list, channel, date):
    name = f"{slug}-{num}.jar"
    return {"id": vid, "version_number": num, "version_type": channel, "game_versions": mc_list,
            "loaders": ["neoforge"], "date_published": date,
            "files": [{"filename": name, "primary": True, "size": 10, "hashes": {"sha512": "a" * 128},
                       "url": f"https://cdn.modrinth.com/data/PROJ0001/versions/{vid}/{name}"}]}


def gh_release(series, ver, mc, pre=False):
    tag = f"{series}-{ver}-mc{mc}"
    asset = f"{series}-{ver}+mc{mc}.jar"
    repo = B.TRUSTED_REPOS[0] if series == "moddingfromamod" else B.TRUSTED_REPOS[1]
    return {"tag_name": tag, "prerelease": pre, "draft": False, "assets": [
        {"name": asset, "size": 5, "digest": "sha256:" + hashlib.sha256(tag.encode()).hexdigest(),
         "browser_download_url": f"https://github.com/{repo}/releases/download/{tag}/{asset.replace('+', '%2B')}"}]}


class FakeWeb:
    def __init__(self):
        self.ess = [mr_version("ess", "EssNew01", "1.5.2", ["1.21.8"], "release", "2026-11-02"),
                    mr_version("ess", "EssNew02", "1.5.2", ["26.3"], "release", "2026-11-02"),
                    mr_version("ess", "EssNew03", "1.5.2", ["1.21.1"], "release", "2026-11-02"),
                    mr_version("ess", "EssOld01", "1.4.1", ["1.21.5"], "release", "2026-01-01")]
        self.svc = [mr_version("svc", "SvcRel01", "2.6.22", ["1.21.8"], "release", "2026-10-01"),
                    mr_version("svc", "SvcBet01", "2.6.27", ["1.21.8"], "beta", "2026-11-20"),
                    mr_version("svc", "SvcBet02", "2.6.27", ["26.3"], "beta", "2026-11-20"),
                    mr_version("svc", "SvcRel02", "2.6.22", ["1.21.1", "1.21"], "release", "2026-10-01"),
                    mr_version("svc", "SvcRel03", "2.6.22", ["1.21.5"], "release", "2026-10-01")]
        self.moddy = [gh_release("moddingfromamod", "1.0.9", "1.21.8"), gh_release("moddingfromamod", "1.0.16", "1.21.8", True),
                      gh_release("moddingfromamod", "1.0.9", "26.3"), gh_release("moddingfromamod", "1.0.10", "1.21.10")]
        self.worlds = [gh_release("isle", "0.1.7", "1.21.8"), gh_release("isle", "0.1.8", "1.21.8", True)]
        self.urls = []

    def __call__(self, url):
        self.urls.append(url)
        if url.endswith("/tag/game_version"):
            return json.dumps([{"version": v, "version_type": t} for v, t in (
                ("1.20.6", "release"), ("1.21", "release"), ("1.21.1", "release"), ("1.21.5", "release"),
                ("1.21.8", "release"), ("1.21.9-rc1", "release"), ("26.3", "release"), ("26.4-snapshot-1", "snapshot"))]).encode()
        if "api.modrinth.com" in url:
            pool = self.ess if "/essential/" in url else self.svc
            mc = None
            if "game_versions" in url:
                mc = json.loads(urllib.parse.unquote(url.split("game_versions=")[1].split("&")[0]))[0]
            return json.dumps([v for v in pool if mc is None or mc in v["game_versions"]]).encode()
        if "maven-metadata" in url:
            vs = ["21.1.200", "21.1.268", "21.5.101", "21.8.50", "21.8.57", "26.3.0.61-beta", "26.3.0.119"]
            return ("<metadata>" + "".join(f"<version>{v}</version>" for v in vs) + "</metadata>").encode()
        if "/repos/jivinstev/ModdyTheWishWatch/releases" in url:
            return json.dumps(self.moddy).encode()
        if "/repos/jivinstev/Moddy-Worlds/releases" in url:
            return json.dumps(self.worlds).encode()
        if "/contents/gradle.properties?ref=moddingfromamod-1.0.9-mc1.21.8" in url:
            return json.dumps({"content": __import__("base64").b64encode(b"neo_version=21.8.57\n").decode()}).encode()
        if "/contents/isle/core.lock" in url:
            return json.dumps({"content": __import__("base64").b64encode(
                b"core_tag=moddingfromamod-1.0.12-mc1.21.8\n").decode()}).encode()
        if "/contents/" in url:
            raise urllib.error.HTTPError(url, 404, "nf", None, None)
        raise OSError(f"unexpected {url}")


class Pin(unittest.TestCase):
    def build(self, web=None, worlds=True):
        web = web or FakeWeb()
        b = PIN.build(web, "2026-12-02.1", worlds, log=lambda *_: None)
        return b, web

    def test_versions_come_from_modrinth_and_need_both_mods(self):
        b, _ = self.build()
        self.assertEqual(sorted(b["versions"], key=lambda v: [int(x) for x in v.split(".")]), ["1.21.1", "1.21.8", "26.3"])

    def test_release_preferred_beta_only_without_one(self):
        b, _ = self.build()
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["voicechat"]["version_id"], "SvcRel01")
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["voicechat"]["channel"], "release")
        self.assertEqual(b["versions"]["26.3"]["mods"]["voicechat"]["channel"], "beta")

    def test_essential_is_current_line_only(self):
        b, _ = self.build()
        self.assertNotIn("1.21.5", b["versions"])        # only Essential 1.4.1 there, its newest is 1.5.2

    def test_moddy_full_and_pre_and_null(self):
        b, _ = self.build()
        m = b["versions"]["1.21.8"]["moddy"]
        self.assertEqual((m["release"]["version"], m["prerelease"]["version"]), ("1.0.9", "1.0.16"))
        self.assertEqual(m["release"]["asset"], "moddingfromamod-1.0.9+mc1.21.8.jar")
        self.assertIsNone(b["versions"]["26.3"]["moddy"]["prerelease"])
        self.assertIsNone(b["versions"]["1.21.1"]["moddy"])

    def test_neoforge_from_moddy_else_newest_release_of_the_line(self):
        b, _ = self.build()
        self.assertEqual(b["versions"]["1.21.8"]["neoforge"], "21.8.57")
        self.assertIn("Moddy", b["versions"]["1.21.8"]["neoforge_from"])
        self.assertEqual(b["versions"]["1.21.1"]["neoforge"], "21.1.268")
        self.assertEqual(b["versions"]["26.3"]["neoforge"], "26.3.0.119")   # Moddy 26.3 pins none in this fake
        self.assertEqual(PIN.neo_newest(["26.3.0.1-beta", "26.3.0.2-beta"], "26.3"), "26.3.0.2-beta")
        self.assertIsNone(PIN.neo_newest(["21.8.57"], "1.21.4"))

    def test_worlds_pinned_with_their_core(self):
        b, _ = self.build()
        isle = b["versions"]["1.21.8"]["worlds"]["isle"]
        self.assertEqual((isle["release"]["version"], isle["release"]["requires_core"]), ("0.1.7", "1.0.12"))
        self.assertEqual(isle["prerelease"]["version"], "0.1.8")
        b2, _ = self.build(worlds=False)
        self.assertIsNone(b2["versions"]["1.21.8"]["worlds"])

    def test_autoModpack_is_a_disabled_slot(self):
        b, web = self.build()
        self.assertFalse(b["mods"]["automodpack"]["enabled"])
        self.assertFalse([u for u in web.urls if "/automodpack/" in u])

    def test_only_the_named_hosts_are_contacted(self):
        _, web = self.build()
        hosts = {u.split("/")[2] for u in web.urls}
        self.assertLessEqual(hosts, {"api.modrinth.com", "maven.neoforged.net", "api.github.com", "github.com"})

    def test_same_inputs_same_bytes_and_unchanged_is_not_rewritten(self):
        a, _ = self.build()
        b, _ = self.build()
        self.assertEqual(B.dumps(a), B.dumps(b))
        with helpers.tempfile.TemporaryDirectory() as d:
            quiet = io.StringIO()
            with redirect_stdout(quiet):
                self.assertEqual(PIN.main(["--out-dir", d, "--date", "2026-12-02"], get=FakeWeb(), log=lambda *_: None), 0)
                self.assertEqual(PIN.main(["--out-dir", d, "--date", "2026-12-02"], get=FakeWeb(), log=lambda *_: None), 0)
            self.assertEqual([p.name for p in pathlib.Path(d).iterdir()], ["2026-12-02.1.json"])
            web = FakeWeb()
            web.moddy.append(gh_release("moddingfromamod", "1.0.17", "1.21.8"))
            PIN.main(["--out-dir", d, "--date", "2026-12-02"], get=web, log=lambda *_: None)
            self.assertEqual(sorted(p.name for p in pathlib.Path(d).iterdir()), ["2026-12-02.1.json", "2026-12-02.2.json"])

    def test_a_worlds_repo_that_cannot_be_read_fails_loudly(self):
        web = FakeWeb()
        def broken(url):
            if "Moddy-Worlds" in url:
                raise urllib.error.HTTPError(url, 403, "no", None, None)
            return FakeWeb.__call__(web, url)
        with self.assertRaisesRegex(PIN.Fail, "--no-worlds"):
            PIN.build(broken, "2026-12-02.1", True, log=lambda *_: None)


if __name__ == "__main__":
    unittest.main()
