"""The bundle: the committed one validates, the schema refuses what it should, fetching finds the right file; and
tools/pin-bundle.py's choices, against a fake Modrinth, NeoForge maven and GitHub."""
import copy, hashlib, importlib.util, io, json, pathlib, tempfile, unittest, urllib.error, urllib.parse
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
MODS_E4ALL_BEFORE = dict(PIN.MODS["e4all"])


class Committed(unittest.TestCase):
    def test_every_committed_bundle_validates_and_is_canonical(self):
        ids = B.local_ids()
        self.assertTrue(ids, "no bundle committed in bundles/")
        for bid in ids:
            p = ROOT / "bundles" / f"{bid}.json"
            b = B.load_local(bid)
            self.assertEqual(p.read_text(encoding="utf-8"), B.dumps(b), f"{p} is not in the canonical form")
            self.assertIn("1.21.8", b["versions"])
            for mc, v in b["versions"].items():
                self.assertEqual(sorted(v["mods"]), sorted(k for k, m in b["mods"].items() if m.get("enabled", True)))

    def test_the_transport_moved_from_essential_to_e4all_and_automodpack(self):
        old = B.load_local("2026-12-02.2")                   # F2: Essential; AutoModpack a disabled slot
        self.assertIn("essential", old["mods"])
        self.assertFalse(old["mods"]["automodpack"]["enabled"])
        new = B.load_local("2026-12-04.1")                   # F13 and F17
        self.assertNotIn("essential", new["mods"])
        self.assertEqual(sorted(k for k, m in new["mods"].items() if m.get("enabled", True)),
                         ["automodpack", "e4all", "voicechat"])
        self.assertFalse(new["mods"]["moddyfriends"]["enabled"])
        self.assertIn("why", new["mods"]["automodpack"])
        for mc, v in new["versions"].items():
            self.assertEqual(v["mods"]["automodpack"]["version_number"], "5.0.0-rc.7")
            self.assertEqual(v["mods"]["automodpack"]["channel"], "beta")
            self.assertNotIn("android", v["mods"]["e4all"]["version_number"])
        self.assertIn("1.21.10", new["versions"])


    def test_the_interim_bundle_pins_moddy_friends_for_1_21_8_only(self):
        b = B.load_local("2026-12-04.2")                     # F21: the one bundle that pins a pre-release
        self.assertIn("pre-release", b["interim"])
        self.assertEqual(list(b["versions"]), ["1.21.8"])
        self.assertNotIn("enabled", b["mods"]["moddyfriends"])
        p = b["versions"]["1.21.8"]["mods"]["moddyfriends"]
        self.assertEqual((p["tag"], p["version_number"], p["prerelease"]), ("moddyfriends-0.1.0-mc1.21.8", "0.1.0", True))
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["e4all"]["version_number"], "2.5.5-neoforge")   # held: tested
        old = B.load_local("2026-12-04.1")
        for mc in old["versions"]:
            if mc != "1.21.8":
                self.assertEqual(b["unsupported"][mc], "Moddy Friends is not released for this version yet")
        for k in ("e4all", "voicechat", "automodpack"):
            self.assertEqual(b["versions"]["1.21.8"]["mods"][k], old["versions"]["1.21.8"]["mods"][k])
        for bid in B.local_ids():                            # no other bundle pins a pre-release of it, but the
            if bid in ("2026-12-04.2", "2026-12-05.1", "2026-12-05.2"):  # ones that keep its friends part
                continue
            o = B.load_local(bid)
            if "interim" in o:                               # F26: a Moddy or Worlds take is interim too, never Friends
                self.assertIn("(F26)", o["interim"], bid)
                for v in o["versions"].values():
                    self.assertFalse(v["mods"]["moddyfriends"].get("prerelease"), bid)

    def test_just_moddy_comes_with_the_interim_friends_pins_kept_exactly(self):
        """#22: 2026-12-05.1 keeps 2026-12-04.2's Play with friends part byte for byte (e4all held at 2.5.5, the interim
        Moddy Friends) and adds Just Moddy on every version with a full Moddy release."""
        old, b = B.load_local("2026-12-04.2"), B.load_local("2026-12-05.1")
        for k in ("schema", "repositories", "mods", "versions", "unsupported", "interim", "summary"):
            self.assertEqual(B.dumps({"x": b[k]}), B.dumps({"x": old[k]}), k)
        self.assertEqual(set(b) - set(old), {"solo"})
        self.assertEqual(list(B.solo_versions(b)), ["1.21.8", "1.21.10", "1.21.11", "26.1.2", "26.2", "26.3"])
        self.assertEqual(b["solo"]["1.21.8"]["moddy"], b["versions"]["1.21.8"]["moddy"]["release"])
        self.assertEqual(B.solo_default(b), "1.21.8")
        for mc, e in b["solo"].items():
            self.assertEqual(e["moddy"]["tag"], f"moddingfromamod-{e['moddy']['version']}-mc{mc}")
            self.assertTrue(e["neoforge_from"].startswith("Moddy moddingfromamod-"))
        self.assertEqual([mc for mc in B.solo_versions(b) if B.friends_supports(b, mc)], ["1.21.8"])
        self.assertEqual(list(B.solo_versions(old)), ["1.21.8"])      # an older bundle: from its versions

    def test_the_newest_bundle_says_why_each_version_is_unsupported(self):
        b = B.newest_local()
        self.assertIn("summary", b)
        self.assertEqual(b["summary"], B.summarize(b))
        un = b["unsupported"]
        self.assertFalse(set(un) & set(b["versions"]))
        for mc in list(b["versions"]) + list(un):
            self.assertGreaterEqual(helpers.V.mc_key(mc), [1, 21, 1])

    def test_the_beta_only_versions_are_never_offered(self):
        """F24: NeoForge only ever had a beta for these (MMVU's versions.json stable:false, checked against NeoForge's
        maven 2026-12-05)."""
        b = B.load_local("2026-12-05.2")
        self.assertEqual(B.beta_only(b), ["1.21.2", "1.21.6", "1.21.7", "1.21.9", "26.1", "26.1.1"])
        for mc in B.beta_only(b):
            self.assertNotIn(mc, b["versions"])
            self.assertNotIn(mc, B.solo_versions(b))
            self.assertNotIn(mc, [m for ms in b["summary"]["unsupported"].values() for m in ms])
            self.assertNotIn(mc, b["summary"]["supported"].split(", "))
        old = B.load_local("2026-12-05.1")
        for k in ("schema", "repositories", "mods", "versions", "interim", "solo"):
            self.assertEqual(B.dumps({"x": b[k]}), B.dumps({"x": old[k]}), k)
        self.assertEqual(B.beta_only(old), [])                         # an older bundle has none, and still reads

    def test_old_bundles_stay(self):
        self.assertIn("2026-12-02.1", B.local_ids())          # invitations naming it must keep working
        self.assertNotIn("unsupported", B.load_local("2026-12-02.1"))

    def test_the_readme_section_matches_the_newest_bundle(self):
        text = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("## Supported versions", text)
        self.assertIn(B.summary_markdown(B.newest_local()), text,
                      "README's Supported versions section is not the newest bundle's summary: paste "
                      "moddy_friends.bundle.summary_markdown(newest_local()) into it")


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
        self.bad(lambda b: v(b)["mods"]["e4all"].update(url="https://example.invalid/e.jar"), "cdn.modrinth.com")
        self.bad(lambda b: v(b)["mods"]["e4all"].update(sha512="ab"), "sha512")
        self.bad(lambda b: v(b)["mods"]["e4all"].update(channel="alpha"), "channel")
        self.bad(lambda b: v(b)["mods"]["e4all"].update(filename="../x.jar"), "filename")
        self.bad(lambda b: v(b)["mods"].pop("voicechat"), "no pin for voicechat")
        self.bad(lambda b: v(b)["mods"].update(moddyfriends=v(b)["mods"]["e4all"]), "disabled slot")
        self.bad(lambda b: b["mods"]["voicechat"].update(enabled=False), "missing or disabled")
        self.bad(lambda b: b["mods"]["e4all"].update(enabled=False), "not exactly one transport")
        self.bad(lambda b: b["mods"].update(essential={"name": "Essential", "modrinth": "essential"}),
                 "not exactly one transport")
        self.bad(lambda b: b["mods"]["moddyfriends"].update(enabled=True), "no pin for moddyfriends")   # enabled needs a pin per version
        self.bad(lambda b: b["mods"]["moddyfriends"].update(github="someone/else"), "this installer's repository")
        self.bad(lambda b: b["mods"]["moddyfriends"].update(modrinth="x"), "not one provider")
        self.bad(lambda b: b["mods"]["automodpack"].update(why=3), "why is not text")
        self.bad(lambda b: b["repositories"].update(moddy="someone/else"), "trusts")
        self.bad(lambda b: v(b)["moddy"]["release"].update(url=v(b)["moddy"]["release"]["url"].replace(
            "jivinstev/ModdyTheWishWatch", "jivinstev/Moddy-Worlds")), "release asset")
        self.bad(lambda b: v(b)["moddy"]["release"].update(asset="other.jar"), "tag and asset")
        self.bad(lambda b: v(b)["moddy"]["release"].update(sha256="0" * 63), "sha256")
        self.bad(lambda b: v(b)["moddy"].pop("unknown"), "release, prerelease and unknown")
        self.bad(lambda b: v(b)["moddy"]["release"].update(sha256_source="guessed"), "sha256_source")
        self.bad(lambda b: v(b)["worlds"].update(moon={"release": None, "prerelease": None, "unknown": None}), "unknown world")
        self.bad(lambda b: v(b).update(neoforge="latest"), "NeoForge")
        def renamed(pin, to):              # F29: the asset and its URL agree, but the jar is not named for its mod id
            pin.update(url=pin["url"].rsplit("/", 1)[0] + "/" + to, asset=to)
        self.bad(lambda b: renamed(v(b)["moddy"]["release"], "moddy-1.0.9.jar"), "asset is not named moddingfromamod-<version>")
        self.bad(lambda b: renamed(v(b)["worlds"]["isle"]["release"], "isle-0.1.7.jar"), "asset is not named moddyisle-<version>")

    def test_unsupported_and_summary(self):
        b = copy.deepcopy(self.w.bundle)
        b["summary"] = B.summarize(b)
        B.validate(b)
        self.assertEqual(b["summary"], {"supported": "1.21.1, 1.21.8, 26.3",
                                        "unsupported": {"no AutoModpack 5.0.0-rc.7 build for NeoForge": ["1.21.9"],
                                                        "no e4all build for NeoForge; no AutoModpack 5.0.0-rc.7 build "
                                                        "for NeoForge": ["1.21.3"]},
                                        "without_moddy": ["1.21.1"]})
        self.bad(lambda b: b.update(summary={**B.summarize(b), "supported": "1.21.1"}), "summary: does not match")
        self.bad(lambda b: b["unsupported"].update({"1.21.8": "no e4all build for NeoForge"}), "one the bundle supports")
        self.bad(lambda b: b["unsupported"].update({"1.21.9": "see https://example.invalid/"}), "short plain sentence")
        self.bad(lambda b: b.update(unsupported=["1.21.9"]), "unsupported: not an object")
        md = B.summary_markdown(b)
        self.assertIn("- **Not with friends, no AutoModpack 5.0.0-rc.7 build for NeoForge:** 1.21.9.", md)
        # F24: beta_only is a sorted list of versions offered nowhere, and the summary leaves them out
        self.bad(lambda b: b.update(beta_only="1.21.6"), "beta_only: not a list")
        self.bad(lambda b: b.update(beta_only=["1.21.8"]), "a beta-only version never is")
        self.bad(lambda b: b.update(beta_only=["26.1", "1.21.6"]), "not sorted")
        self.bad(lambda b: b.update(beta_only=["../x"]), "not a Minecraft version")
        bb = copy.deepcopy(b)
        bb["beta_only"] = ["1.21.9"]
        bb["summary"] = B.summarize(bb)
        B.validate(bb)
        self.assertNotIn("1.21.9", B.summary_markdown(bb))
        self.assertEqual(bb["unsupported"]["1.21.9"], b["unsupported"]["1.21.9"])     # an older installer still says why
        self.assertIn("Supported without Moddy** (Moddy has no full release there yet): 1.21.1.", md)
        self.assertIn("- **Just Moddy** (NeoForge and Moddy, no multiplayer mods): 1.21.8, 26.3.", md)

    def test_solo_is_recorded_apart_and_agrees_with_versions(self):
        """#22: Just Moddy's versions (`solo`) are their own key; a bundle without one offers it where `versions` pin a
        full Moddy release; a version in both is the same NeoForge and Moddy."""
        self.assertEqual(list(B.solo_versions(self.w.bundle)), ["1.21.8", "26.3"])      # no `solo`: derived
        b = self.w.make_solo()
        self.assertEqual(list(B.solo_versions(b)), ["1.21.8", "1.21.10", "26.3"])
        self.assertTrue(B.solo_supports(b, "1.21.10") and not B.friends_supports(b, "1.21.10"))
        self.assertFalse(B.solo_supports(b, "1.21.1"))                                   # no Moddy release there
        self.assertEqual(B.solo_default(b), "26.3")
        self.assertIn("; of these, Just Moddy only: 1.21.10.", B.summary_markdown(b))
        s = lambda b: b["solo"]
        self.bad(lambda b: s(b).pop("26.3"), "solo: no entry for 26.3")
        self.bad(lambda b: s(b)["1.21.8"].update(neoforge="21.8.50"), "NeoForge is not versions.1.21.8's")
        self.bad(lambda b: s(b).update({"1.21.8": {**s(b)["1.21.8"], "moddy": b["versions"]["1.21.8"]["moddy"]["prerelease"]}}),
                 "moddy is not versions.1.21.8.moddy.release")
        self.bad(lambda b: s(b)["1.21.10"].update(moddy=None), "no Moddy release")
        self.bad(lambda b: s(b)["1.21.10"].pop("neoforge_from"), "want neoforge, neoforge_from and moddy")
        self.bad(lambda b: s(b)["1.21.10"].update(neoforge="latest"), "no NeoForge version")
        self.bad(lambda b: s(b)["1.21.10"]["moddy"].update(url=s(b)["1.21.10"]["moddy"]["url"].replace(
            "jivinstev/ModdyTheWishWatch", "someone/else")), "release asset")
        self.bad(lambda b: s(b).update({"1.21.9": s(b)["1.21.10"]}), "asset is not Moddy's jar for Minecraft 1.21.9")
        self.bad(lambda b: b.update(solo=["1.21.10"]), "solo: not an object")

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

    def test_fetch_from_the_rolling_release_first(self):
        # F27: bundle-<id>.json on the `bundles` release, by a plain download, before the API's release list
        other = copy.deepcopy(self.w.bundle)
        other["id"] = "2026-12-07.3"
        self.w.blobs[B.DOWNLOADS + "bundle-2026-12-07.3.json"] = B.dumps(other).encode("utf-8")
        self.assertEqual(B.fetch("2026-12-07.3", self.w, local=False)["id"], "2026-12-07.3")
        self.assertNotIn(f"releases:{B.FRIENDS_REPO}", self.w.calls)
        with self.assertRaisesRegex(B.BadBundle, "not published"):     # local=False: the folder is not read
            B.fetch("2026-12-02.1", self.w, self.w.bundle_dir, local=False)

    def test_current_is_downloaded_and_a_newer_schema_says_what_to_do(self):
        self.assertEqual(B.CURRENT_URL, "https://github.com/jivinstev/moddy-friends/releases/download/bundles/current.json")
        with self.assertRaisesRegex(B.BadBundle, "Moddy Friends needs the internet"):
            B.current(self.w)
        self.w.blobs[B.CURRENT_URL] = B.dumps(self.w.bundle).encode("utf-8")
        self.assertEqual(B.current(self.w)["id"], "2026-12-02.1")
        newer = copy.deepcopy(self.w.bundle)
        newer["schema"] = B.SCHEMA + 1
        self.w.blobs[B.CURRENT_URL] = B.dumps(newer).encode("utf-8")
        with self.assertRaisesRegex(B.BadBundle, "download the newest Moddy Friends installer from "
                                                  "www.moddythewishwatch.com/friends"):
            B.current(self.w)
        newer["schema"] = 0
        with self.assertRaisesRegex(B.BadBundle, "schema 0, this installer reads 1"):
            B.validate(newer)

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


def gh_release(series, ver, mc, pre=False, ladder=False, recut=None):
    tag = f"{series}-{ver}-mc{mc}" + (f"-r{recut}" if recut else "")   # -rN: Port CI's port-only re-cut, same jar name
    asset = f"{series if series in ('moddingfromamod', 'moddyfriends') else 'moddy' + series}-{ver}+mc{mc}.jar"
    if ladder:                                   # Port CI's naming (the version ladder): <mod>-<mc>-<ver>.jar
        asset = f"{series}-{mc}-{ver}.jar"
    repo = {"moddingfromamod": B.TRUSTED_REPOS[0], "moddyfriends": B.FRIENDS_REPO}.get(series, B.TRUSTED_REPOS[1])
    size = len(FakeWeb.jar_bytes(None, tag))
    return {"tag_name": tag, "prerelease": pre, "draft": False, "assets": [
        {"name": asset, "size": size, "digest": "sha256:" + hashlib.sha256(FakeWeb.jar_bytes(None, tag)).hexdigest(),
         "browser_download_url": f"https://github.com/{repo}/releases/download/{tag}/{asset.replace('+', '%2B')}"}]}


class FakeWeb:
    def __init__(self):
        self.e4a = [mr_version("e4all", "E4aRel01", "2.5.5-neoforge", ["1.21.1", "1.21.5", "1.21.8", "26.3"], "release",
                               "2026-11-02"),
                    mr_version("e4all", "E4aAnd01", "2.5.6-neoforge-android", ["1.21.6", "1.21.8"], "release",
                               "2026-11-20")]      # newer, but a build for Android: never pinned
        self.amp = [mr_version("amp", "AmpRc007", "5.0.0-rc.7", ["1.21.1", "1.21.8", "26.3"], "beta", "2026-11-01"),
                    mr_version("amp", "AmpNew01", "5.0.1", ["1.21.5", "1.21.8"], "release", "2026-11-25")]
        self.svc = [mr_version("svc", "SvcRel01", "2.6.22", ["1.21.8"], "release", "2026-10-01"),
                    mr_version("svc", "SvcBet01", "2.6.27", ["1.21.8"], "beta", "2026-11-20"),
                    mr_version("svc", "SvcBet02", "2.6.27", ["26.3"], "beta", "2026-11-20"),
                    mr_version("svc", "SvcRel02", "2.6.22", ["1.21.1", "1.21"], "release", "2026-10-01"),
                    mr_version("svc", "SvcRel03", "2.6.22", ["1.21.5"], "release", "2026-10-01")]
        self.moddy = [gh_release("moddingfromamod", "1.0.9", "1.21.8"), gh_release("moddingfromamod", "1.0.16", "1.21.8", True),
                      gh_release("moddingfromamod", "1.0.9", "26.3"), gh_release("moddingfromamod", "1.0.10", "1.21.10")]
        self.worlds = [gh_release("isle", "0.1.7", "1.21.8"), gh_release("isle", "0.1.8", "1.21.8", True)]
        self.friends = []             # Moddy Friends' releases (this repository's): none until a test adds some
        self.urls = []
        self.api_down = False
        self.pages = None             # None: release pages refused (403); else {tag: "full" | "pre"}
        self.neos = ["21.1.200", "21.1.268", "21.5.101", "21.8.50", "21.8.57", "26.3.0.61-beta", "26.3.0.119"]

    def jar_bytes(self, tag):
        return ("jar of " + tag).encode()

    def __call__(self, url):
        self.urls.append(url)
        if self.api_down and url.startswith("https://api.github.com/"):
            raise urllib.error.HTTPError(url, 403, "refused", None, None)
        if url.startswith("https://github.com/") and "/releases/tag/" in url:
            tag = urllib.parse.unquote(url.rsplit("/", 1)[1])
            if self.pages is None:
                raise urllib.error.HTTPError(url, 403, "refused", None, None)
            if tag not in self.pages:
                raise urllib.error.HTTPError(url, 404, "nf", None, None)
            return ('<span class="Label">Pre-release</span>' if self.pages[tag] == "pre" else "<h1>Release</h1>").encode()
        if url.startswith("https://github.com/") and "/releases/download/" in url:
            tag = url.split("/releases/download/")[1].split("/")[0]
            if tag in {r["tag_name"] for r in self.moddy + self.worlds + self.friends}:
                return self.jar_bytes(tag)
            raise urllib.error.HTTPError(url, 404, "nf", None, None)
        if url.endswith("/tag/game_version"):
            return json.dumps([{"version": v, "version_type": t} for v, t in (
                ("1.20.6", "release"), ("1.21", "release"), ("1.21.1", "release"), ("1.21.5", "release"),
                ("1.21.6", "release"),
                ("1.21.8", "release"), ("1.21.9-rc1", "release"), ("26.3", "release"), ("26.4-snapshot-1", "snapshot"))]).encode()
        if "api.modrinth.com" in url:
            pool = self.e4a if "/e4all/" in url else self.amp if "/automodpack/" in url else self.svc
            mc = None
            if "game_versions" in url:
                mc = json.loads(urllib.parse.unquote(url.split("game_versions=")[1].split("&")[0]))[0]
            return json.dumps([v for v in pool if mc is None or mc in v["game_versions"]]).encode()
        if "maven-metadata" in url:
            vs = self.neos
            return ("<metadata>" + "".join(f"<version>{v}</version>" for v in vs) + "</metadata>").encode()
        if "/repos/jivinstev/ModdyTheWishWatch/releases" in url:
            return json.dumps(self.moddy).encode()
        if "/repos/jivinstev/Moddy-Worlds/releases" in url:
            return json.dumps(self.worlds).encode()
        if f"/repos/{B.FRIENDS_REPO}/releases" in url:
            return json.dumps(self.friends).encode()
        if "/contents/gradle.properties?ref=moddingfromamod-1.0.9-mc1.21.8" in url:
            return json.dumps({"content": __import__("base64").b64encode(b"neo_version=21.8.57\n").decode()}).encode()
        if "/contents/isle/core.lock" in url:
            return json.dumps({"content": __import__("base64").b64encode(
                b"core_tag=moddingfromamod-1.0.12-mc1.21.8\n").decode()}).encode()
        if "/contents/" in url:
            raise urllib.error.HTTPError(url, 404, "nf", None, None)
        raise OSError(f"unexpected {url}")


class FakeGit:
    """git ls-remote and a file at a tag, from the fake web's releases (a tag with no release too)."""
    def __init__(self, web):
        self.web, self.calls = web, []

    def __call__(self, args, cwd=None):
        self.calls.append(args)
        if args[0] == "ls-remote":
            rels = (self.web.moddy if "ModdyTheWishWatch" in args[-1] else self.web.friends if B.FRIENDS_REPO in args[-1]
                    else self.web.worlds)
            tags = [r["tag_name"] for r in rels] + (["isle-0.1.9-mc1.21.8"] if "Moddy-Worlds" in args[-1] else [])
            return "".join(f"0000\trefs/tags/{t}\n" for t in tags).encode()
        if args[0] == "show":
            ref, path = args[1].split(":", 1)
            if path.endswith("core.lock"):
                return b"core_tag=moddingfromamod-1.0.12-mc1.21.8\n"
            if path == "gradle.properties" and ref.endswith("moddingfromamod-1.0.9-mc1.21.8"):
                return b"neo_version=21.8.57\n"
            raise OSError("no such path")
        return b""


class Pin(unittest.TestCase):
    def build(self, web=None, worlds=True, interim=False):
        web = web or FakeWeb()
        b = PIN.build(web, "2026-12-02.1", worlds, log=lambda *_: None, git=FakeGit(web), interim=interim)
        return b, web

    def test_versions_come_from_modrinth_and_need_both_mods(self):
        b, _ = self.build()
        self.assertEqual(sorted(b["versions"], key=lambda v: [int(x) for x in v.split(".")]), ["1.21.1", "1.21.8", "26.3"])

    def test_release_preferred_beta_only_without_one(self):
        b, _ = self.build()
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["voicechat"]["version_id"], "SvcRel01")
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["voicechat"]["channel"], "release")
        self.assertEqual(b["versions"]["26.3"]["mods"]["voicechat"]["channel"], "beta")

    def test_automodpack_is_its_pinned_version_and_e4all_never_an_android_build(self):
        b, _ = self.build()
        self.assertNotIn("1.21.5", b["versions"])        # AutoModpack 5.0.1 only there, never its pinned 5.0.0-rc.7
        v = b["versions"]["1.21.8"]["mods"]
        self.assertEqual((v["automodpack"]["version_id"], v["automodpack"]["channel"]), ("AmpRc007", "beta"))
        self.assertEqual(v["e4all"]["version_id"], "E4aRel01")
        self.assertEqual(b["mods"]["automodpack"]["version"], "5.0.0-rc.7")
        self.assertNotIn("skip", b["mods"]["e4all"])

    def test_every_left_out_version_carries_its_reason(self):
        b, _ = self.build()
        self.assertEqual(b["unsupported"], {
            "1.21.5": "no AutoModpack 5.0.0-rc.7 build for NeoForge",
            "1.21.6": "no e4all build for NeoForge; no Simple Voice Chat build for NeoForge; "
                      "no AutoModpack 5.0.0-rc.7 build for NeoForge"})
        self.assertEqual(b["summary"]["supported"], "1.21.1, 1.21.8, 26.3")
        self.assertEqual(b["summary"]["without_moddy"], ["1.21.1"])
        self.assertEqual(b["summary"]["unsupported"]["no AutoModpack 5.0.0-rc.7 build for NeoForge"], ["1.21.5"])
        self.assertNotIn("1.20.6", b["unsupported"])              # below the floor: never a candidate
        self.assertNotIn("1.21.9-rc1", b["unsupported"])

    def test_a_version_neoforge_only_ever_had_a_beta_for_is_never_offered(self):
        """F24: 1.21.6 (only a NeoForge beta) and 26.3 (its release taken away here, so only the beta is left, while
        every mod and a full Moddy release are there) are in `beta_only`, in neither versions nor solo, in `unsupported`
        with the words an older installer shows, and not in the summary at all."""
        web = FakeWeb()
        web.neos = [v for v in web.neos if v != "26.3.0.119"] + ["21.6.3-beta", "21.6.9-beta"]
        b, _ = self.build(web)
        self.assertEqual(b["beta_only"], ["1.21.6", "26.3"])
        self.assertEqual(B.beta_only(b), ["1.21.6", "26.3"])
        for mc in ("1.21.6", "26.3"):
            self.assertNotIn(mc, b["versions"])
            self.assertNotIn(mc, b["solo"])
            self.assertEqual(b["unsupported"][mc], PIN.BETA_WHY)
            self.assertNotIn(mc, B.summary_markdown(b))
            self.assertNotIn(mc, json.dumps(b["summary"]))
        self.assertEqual(B.beta_only_line("1.21.6"),
                         "Minecraft 1.21.6 only ever had a test version of NeoForge, so Moddy can't be added to it.")
        self.assertTrue(PIN.neo_beta_only(["21.6.3-beta"], "1.21.6"))
        self.assertFalse(PIN.neo_beta_only(["21.6.3-beta", "21.6.4"], "1.21.6"))
        self.assertFalse(PIN.neo_beta_only([], "1.21.6"))              # none at all is another reason, not this one
        b2, _ = self.build()
        self.assertEqual(b2["beta_only"], [])

    def test_why_left_out(self):
        pin = {"version_number": "1.5.2"}
        self.assertEqual(PIN.why_left_out({"e4all": pin, "voicechat": pin, "automodpack": pin}), "")
        self.assertEqual(PIN.why_left_out({"e4all": None, "voicechat": pin, "automodpack": pin}),
                         "no e4all build for NeoForge")
        self.assertEqual(PIN.why_left_out({"automodpack": None, "voicechat": None, "e4all": pin}),
                         "no Simple Voice Chat build for NeoForge; no AutoModpack 5.0.0-rc.7 build for NeoForge")

    def test_moddy_full_and_pre_and_null(self):
        b, _ = self.build()
        m = b["versions"]["1.21.8"]["moddy"]
        self.assertEqual((m["release"]["version"], m["prerelease"]["version"]), ("1.0.9", "1.0.16"))
        self.assertEqual(m["release"]["asset"], "moddingfromamod-1.0.9+mc1.21.8.jar")
        self.assertIsNone(b["versions"]["26.3"]["moddy"]["prerelease"])
        self.assertIsNone(b["versions"]["1.21.1"]["moddy"])

    def test_a_port_fix_re_cut_is_followed_and_ranks_above_its_first_cut(self):
        web = FakeWeb()
        web.moddy += [gh_release("moddingfromamod", "1.0.9", "26.3", recut=2), gh_release("moddingfromamod", "1.0.9", "26.3", recut=3, pre=True),
                      gh_release("moddingfromamod", "1.0.8", "26.3", recut=5)]
        b, _ = self.build(web)
        m = b["versions"]["26.3"]["moddy"]
        self.assertEqual((m["release"]["tag"], m["release"]["version"]), ("moddingfromamod-1.0.9-mc26.3-r2", "1.0.9"))
        self.assertEqual(m["release"]["asset"], "moddingfromamod-1.0.9+mc26.3.jar")
        self.assertEqual(m["prerelease"]["tag"], "moddingfromamod-1.0.9-mc26.3-r3")
        self.assertEqual(b["versions"]["1.21.8"]["moddy"]["release"]["tag"], "moddingfromamod-1.0.9-mc1.21.8")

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

    def test_moddy_friends_is_a_disabled_slot_while_it_has_no_release(self):
        b, web = self.build()
        self.assertFalse(b["mods"]["moddyfriends"]["enabled"])
        self.assertEqual(b["mods"]["moddyfriends"]["github"], B.FRIENDS_REPO)
        self.assertNotIn("interim", b)
        for v in b["versions"].values():
            self.assertNotIn("moddyfriends", v["mods"])
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.1.0", "1.21.8", True)]   # a pre-release counts only with --interim
        b, _ = self.build(web)
        self.assertFalse(b["mods"]["moddyfriends"]["enabled"])
        self.assertEqual(sorted(b["versions"], key=helpers.V.mc_key), ["1.21.1", "1.21.8", "26.3"])

    def test_moddy_friends_full_releases_only_and_a_version_without_one_is_left_out(self):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.1.0", "1.21.8"), gh_release("moddyfriends", "0.2.0", "1.21.8", True),
                       gh_release("moddyfriends", "0.2.0", "26.3", True)]
        b, _ = self.build(web)
        self.assertNotIn("enabled", b["mods"]["moddyfriends"])
        self.assertNotIn("interim", b)
        self.assertEqual(list(b["versions"]), ["1.21.8"])
        p = b["versions"]["1.21.8"]["mods"]["moddyfriends"]
        data = web.jar_bytes("moddyfriends-0.1.0-mc1.21.8")
        self.assertEqual(p, {"tag": "moddyfriends-0.1.0-mc1.21.8", "version_number": "0.1.0", "prerelease": False,
                             "filename": "moddyfriends-0.1.0+mc1.21.8.jar", "size": len(data),
                             "sha512": hashlib.sha512(data).hexdigest(),
                             "url": f"https://github.com/{B.FRIENDS_REPO}/releases/download/moddyfriends-0.1.0-mc1.21.8/"
                                    "moddyfriends-0.1.0%2Bmc1.21.8.jar"})
        self.assertEqual(b["unsupported"]["1.21.1"], "Moddy Friends is not released for this version yet")
        self.assertEqual(b["unsupported"]["26.3"], "Moddy Friends is not released for this version yet")
        self.assertEqual(b["unsupported"]["1.21.5"], "no AutoModpack 5.0.0-rc.7 build for NeoForge")   # the first reason

    def test_moddy_friends_from_the_version_ladder_s_port_ci_naming(self):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.2.0", "1.21.8", ladder=True),
                       gh_release("moddyfriends", "0.2.0", "26.3", ladder=True)]
        b, _ = self.build(web)
        self.assertEqual(list(b["versions"]), ["1.21.8", "26.3"])
        p = b["versions"]["26.3"]["mods"]["moddyfriends"]
        data = web.jar_bytes("moddyfriends-0.2.0-mc26.3")
        self.assertEqual((p["tag"], p["filename"], p["prerelease"], p["sha512"]),
                         ("moddyfriends-0.2.0-mc26.3", "moddyfriends-26.3-0.2.0.jar", False, hashlib.sha512(data).hexdigest()))
        self.assertEqual(p["url"], f"https://github.com/{B.FRIENDS_REPO}/releases/download/moddyfriends-0.2.0-mc26.3/"
                                   "moddyfriends-26.3-0.2.0.jar")
        web.api_down, web.pages = True, {"moddyfriends-0.2.0-mc1.21.8": "full", "moddyfriends-0.2.0-mc26.3": "full"}
        b, _ = self.build(web)                                  # without the API: the ladder's file name too
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["moddyfriends"]["filename"], "moddyfriends-1.21.8-0.2.0.jar")

    def test_take_pins_a_chosen_pre_release_as_the_release_and_says_so(self):
        web = FakeWeb()
        web.moddy.append(gh_release("moddingfromamod", "1.0.17", "1.21.8", True))  # a newer pre-release than the one taken
        b = PIN.build(web, "2026-12-02.1", True, log=lambda *_: None, git=FakeGit(web),
                      take={"moddy": "1.0.16", "isle": "0.1.8"})
        v = b["versions"]["1.21.8"]
        self.assertEqual(v["moddy"]["release"]["version"], "1.0.16")          # the chosen one, not the newest pre-release
        self.assertEqual(v["moddy"]["prerelease"]["version"], "1.0.17")       # the newest pre-release kept as it was
        self.assertEqual(v["worlds"]["isle"]["release"]["version"], "0.1.8")
        self.assertEqual(v["worlds"]["isle"]["release"]["requires_core"], "1.0.12")
        self.assertEqual(b["versions"]["26.3"]["moddy"]["release"]["version"], "1.0.9")   # no 1.0.16 there: unchanged
        self.assertIn("Moddy 1.0.16", b["interim"])
        self.assertIn("Moddy Worlds Isle 0.1.8", b["interim"])
        self.assertEqual(b["solo"]["1.21.8"]["moddy"]["version"], "1.0.16")   # Just Moddy agrees
        B.validate(b)

    def test_take_of_a_release_nobody_has_is_refused(self):
        web = FakeWeb()
        with self.assertRaises(PIN.Fail):
            PIN.build(web, "2026-12-02.1", True, log=lambda *_: None, git=FakeGit(web), take={"arena": "9.9.9"})

    def test_interim_takes_a_pre_release_and_says_so(self):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.1.0", "1.21.8", True)]
        b, _ = self.build(web, interim=True)
        self.assertEqual(list(b["versions"]), ["1.21.8"])
        self.assertTrue(b["versions"]["1.21.8"]["mods"]["moddyfriends"]["prerelease"])
        self.assertEqual(b["interim"], "Moddy Friends 0.1.0 for 1.21.8 is a pre-release, pinned until the version "
                                       "ladder's full releases replace it (F21)")
        web.friends.append(gh_release("moddyfriends", "0.0.9", "1.21.8"))   # a full release wins over a pre-release
        b, _ = self.build(web, interim=True)
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["moddyfriends"]["version_number"], "0.0.9")
        self.assertNotIn("interim", b)

    def test_interim_without_the_api_reads_the_release_page_and_never_pins_an_unknown(self):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.1.0", "1.21.8", True)]
        web.api_down = True
        web.pages = {"moddyfriends-0.1.0-mc1.21.8": "pre"}
        b, _ = self.build(web, interim=True)
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["moddyfriends"]["sha512"],
                         hashlib.sha512(web.jar_bytes("moddyfriends-0.1.0-mc1.21.8")).hexdigest())
        web.pages = None                                                     # the flag cannot be read: not pinned
        b, _ = self.build(web, interim=True)
        self.assertFalse(b["mods"]["moddyfriends"]["enabled"])

    def test_hold_pins_a_modrinth_mod_to_one_version_and_says_why(self):
        web = FakeWeb()
        web.e4a.append(mr_version("e4all", "E4aOld01", "2.5.4-neoforge", ["1.21.8"], "release", "2026-10-01"))
        b = PIN.build(web, "2026-12-02.1", True, log=lambda *_: None, git=FakeGit(web), holds={"e4all": "2.5.4-neoforge"})
        self.assertEqual(list(b["versions"]), ["1.21.8"])
        self.assertEqual(b["versions"]["1.21.8"]["mods"]["e4all"]["version_id"], "E4aOld01")
        self.assertEqual(b["mods"]["e4all"]["version"], "2.5.4-neoforge")
        self.assertIn("pin-bundle --hold", b["mods"]["e4all"]["why"])
        self.assertEqual(b["unsupported"]["1.21.1"], "no e4all 2.5.4-neoforge build for NeoForge")
        self.assertEqual(MODS_E4ALL_BEFORE, PIN.MODS["e4all"])            # the table itself is untouched
        with self.assertRaisesRegex(PIN.Fail, "not a Modrinth mod"):
            PIN.build(web, "2026-12-02.1", True, log=lambda *_: None, git=FakeGit(web), holds={"moddyfriends": "0.1.0"})
        with helpers.tempfile.TemporaryDirectory() as d, redirect_stdout(io.StringIO()):
            with self.assertRaises(SystemExit):
                PIN.main(["--out-dir", d, "--hold", "e4all"], get=FakeWeb(), log=lambda *_: None)

    def test_the_main_entry_takes_interim(self):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.1.0", "1.21.8", True)]
        with helpers.tempfile.TemporaryDirectory() as d:
            self.assertEqual(PIN.main(["--out-dir", d, "--date", "2026-12-04", "--interim"], get=web, log=lambda *_: None), 0)
            b = B.load_local("2026-12-04.1", d)
            self.assertIn("interim", b)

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

    def test_with_the_api_every_flag_and_digest_comes_from_it(self):
        b, _ = self.build()
        for e in (b["versions"]["1.21.8"]["moddy"], b["versions"]["1.21.8"]["worlds"]["isle"]):
            self.assertIsNone(e["unknown"])
            self.assertEqual(e["release"]["sha256_source"], "github-digest")

    def test_without_the_api_release_pages_give_the_flag(self):
        web = FakeWeb()
        web.api_down = True
        web.pages = {r["tag_name"]: ("pre" if r["prerelease"] else "full") for r in web.moddy + web.worlds}
        b, _ = self.build(web)
        m = b["versions"]["1.21.8"]["moddy"]
        self.assertEqual((m["release"]["version"], m["prerelease"]["version"], m["unknown"]), ("1.0.9", "1.0.16", None))
        self.assertEqual(m["release"]["sha256_source"], "computed")
        self.assertEqual(m["release"]["sha256"], hashlib.sha256(web.jar_bytes("moddingfromamod-1.0.9-mc1.21.8")).hexdigest())
        self.assertEqual(b["versions"]["1.21.8"]["neoforge"], "21.8.57")       # read with git at the tag
        isle = b["versions"]["1.21.8"]["worlds"]["isle"]
        # isle-0.1.9 is a tag with no release (its page is a 404): skipped
        self.assertEqual((isle["release"]["version"], isle["prerelease"]["version"]), ("0.1.7", "0.1.8"))
        self.assertEqual(isle["release"]["requires_core"], "1.0.12")
        self.assertEqual(isle["release"]["asset"], "moddyisle-0.1.7+mc1.21.8.jar")
        self.assertFalse([u for u in web.urls if u.startswith("https://api.github.com/") and "contents" not in u
                          and "releases?" not in u])

    def test_without_api_or_pages_the_flag_is_unknown_never_guessed(self):
        web = FakeWeb()
        web.api_down = True
        b, _ = self.build(web)
        m = b["versions"]["1.21.8"]["moddy"]
        self.assertEqual((m["release"], m["prerelease"], m["unknown"]["version"]), (None, None, "1.0.16"))
        isle = b["versions"]["1.21.8"]["worlds"]["isle"]
        self.assertEqual((isle["release"], isle["unknown"]["version"]), (None, "0.1.8"))   # 0.1.9's jar 404s
        self.assertEqual(isle["unknown"]["sha256_source"], "computed")
        self.assertEqual(B.dumps(b), B.dumps(self.build(web)[0]))



PC = load_tool("pin-check")


class Follow(unittest.TestCase):
    """pin-bundle --follow (F27): only Moddy's and Moddy Worlds' newer full releases move; the friends part is held."""

    def base(self, **kw):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.2.0", "1.21.8"), gh_release("moddyfriends", "0.2.0", "26.3")]
        return PIN.build(web, "2026-12-05.1", True, log=lambda *_: None, git=FakeGit(web), **kw)

    def web(self):
        web = FakeWeb()
        web.friends = [gh_release("moddyfriends", "0.2.0", "1.21.8"), gh_release("moddyfriends", "0.2.0", "26.3")]
        return web

    def follow(self, web, base):
        return PIN.build_follow(web, "2026-12-06.1", base, log=lambda *_: None, git=FakeGit(web))

    def test_a_new_id_comes_after_the_published_one_too(self):
        """The follow workflow publishes without committing, so a bundle made from a checkout must not reuse its id."""
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(PIN.next_id(pathlib.Path(d), "2026-12-06"), "2026-12-06.1")
            self.assertEqual(PIN.next_id(pathlib.Path(d), "2026-12-06", ["2026-12-06.2", None]), "2026-12-06.3")
            self.assertEqual(PIN.next_id(pathlib.Path(d), "2026-12-07", ["2026-12-06.2"]), "2026-12-07.1")
        web = self.web()
        self.assertIsNone(PIN.published_id(web))                    # no current.json on the fake release: None
        raw = (ROOT / "bundles" / "2026-12-05.4.json").read_bytes()
        self.assertEqual(PIN.published_id(lambda url: raw if url == B.CURRENT_URL else None), "2026-12-05.4")

    def test_nothing_new_moves_nothing(self):
        base = self.base()
        b = self.follow(self.web(), base)
        self.assertTrue(PIN.same(b, base))
        self.assertEqual(PC.plan(b, base)["kind"], "none")

    def test_a_new_full_moddy_release_moves_and_everything_else_is_held(self):
        base = self.base()
        web = self.web()
        web.moddy.append(gh_release("moddingfromamod", "1.0.17", "1.21.8"))            # a full release: followed
        web.moddy.append(gh_release("moddingfromamod", "1.0.18", "1.21.8", True))      # a pre-release: never
        web.worlds.append(gh_release("isle", "0.1.9", "1.21.8"))
        web.e4a.insert(0, mr_version("e4all", "E4aNew01", "2.6.0-neoforge", ["1.21.8", "26.3", "1.21.6"], "release",
                                     "2026-12-01"))                                    # newer e4all: held
        web.svc.append(mr_version("svc", "SvcRel06", "2.6.22", ["1.21.6"], "release", "2026-10-01"))
        web.friends.append(gh_release("moddyfriends", "0.3.0", "1.21.8"))              # newer Moddy Friends: held
        b = self.follow(web, base)
        v = b["versions"]["1.21.8"]
        self.assertEqual(v["moddy"]["release"]["version"], "1.0.17")
        self.assertEqual(v["moddy"]["prerelease"], base["versions"]["1.21.8"]["moddy"]["prerelease"])
        self.assertEqual(v["worlds"]["isle"]["release"]["version"], "0.1.9")
        self.assertEqual(v["worlds"]["isle"]["release"]["requires_core"], "1.0.12")
        self.assertEqual(b["solo"]["1.21.8"]["moddy"]["version"], "1.0.17")
        for k in ("mods", "unsupported", "beta_only"):
            self.assertEqual(b[k], base[k], k)
        self.assertEqual(list(b["versions"]), list(base["versions"]))                  # no version added or removed
        for mc in b["versions"]:
            self.assertEqual(b["versions"][mc]["mods"], base["versions"][mc]["mods"], mc)
        self.assertEqual(b["versions"]["26.3"], base["versions"]["26.3"])
        self.assertNotIn("interim", b)
        p = PC.plan(b, base)
        self.assertEqual((p["kind"], p["versions"]), ("pins", ["1.21.8"]))
        B.validate(b)

    def test_a_pin_never_moves_backwards_and_a_chosen_pre_release_is_kept_until_passed(self):
        base = self.base(take={"moddy": "1.0.16"})
        self.assertIn("Moddy 1.0.16", base["interim"])
        b = self.follow(self.web(), base)                                   # newest full is 1.0.9: 1.0.16 is kept
        self.assertEqual(b["versions"]["1.21.8"]["moddy"]["release"]["version"], "1.0.16")
        self.assertEqual(b["interim"], "Moddy 1.0.16 chosen by the maintainer ahead of a full release (F26)")
        web = self.web()
        web.moddy.append(gh_release("moddingfromamod", "1.0.17", "1.21.8"))
        b = self.follow(web, base)
        self.assertEqual(b["versions"]["1.21.8"]["moddy"]["release"]["version"], "1.0.17")
        self.assertNotIn("interim", b)

    def test_without_the_release_list_it_refuses(self):
        web = self.web()
        base = self.base()
        web.api_down = True
        with self.assertRaisesRegex(PIN.Fail, "--follow: GitHub's release list"):
            self.follow(web, base)

    def test_the_main_entry(self):
        base = self.base()
        web = self.web()
        web.moddy.append(gh_release("moddingfromamod", "1.0.17", "1.21.8"))
        with helpers.tempfile.TemporaryDirectory() as d:
            (pathlib.Path(d) / "2026-12-05.1.json").write_text(B.dumps(base), encoding="utf-8")
            self.assertEqual(PIN.main(["--out-dir", d, "--date", "2026-12-06", "--follow", "2026-12-05.1"], get=self.web(),
                                       log=lambda *_: None), 0)
            self.assertEqual(B.local_ids(d), ["2026-12-05.1"])                  # unchanged: nothing written
            self.assertEqual(PIN.main(["--out-dir", d, "--date", "2026-12-06", "--follow", "2026-12-05.1"], get=web,
                                       log=lambda *_: None), 0)
            self.assertEqual(B.local_ids(d), ["2026-12-05.1", "2026-12-06.1"])
            self.assertEqual(PIN.main(["--out-dir", d, "--follow", "2026-12-01.1"], get=web, log=lambda *_: None), 1)
            with redirect_stdout(io.StringIO()), self.assertRaises(SystemExit), \
                    __import__("contextlib").redirect_stderr(io.StringIO()):
                PIN.main(["--out-dir", d, "--follow", "2026-12-05.1", "--take", "moddy=1.0.16"], get=web)


if __name__ == "__main__":
    unittest.main()
