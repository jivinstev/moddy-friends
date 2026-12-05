"""Fixtures shared by the tests: fake mod jars, a fake bundle that pins them, a fake network."""
import hashlib, io, json, pathlib, sys, tempfile, unittest, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from moddy_friends import bundle as B, invite as V  # noqa: E402

UUID = "0123456789abcdef0123456789abcdef"


def jar(modid, extra=""):
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        z.writestr("META-INF/neoforge.mods.toml", f'modLoader="javafml"\n[[mods]]\nmodId="{modid}"\nversion="1"\n{extra}')
    return b.getvalue()


def mr_url(n, name):
    return f"https://cdn.modrinth.com/data/PROJ000{n}/versions/VERS000{n}/{name}"


class World:
    """A fake universe: jars at URLs, a bundle pinning them, Mojang's name lookup."""

    def __init__(self, tmp):
        self.tmp = pathlib.Path(tmp)
        self.blobs = {}
        self.calls = []
        self.accounts = {"exampleplayer": {"id": UUID, "name": "ExamplePlayer"}}
        self.mojang_down = False
        mods, versions = {}, {}
        for mc, neo, moddy in (("1.21.1", "21.1.268", None), ("1.21.8", "21.8.57", ("1.0.9", "1.0.16")),
                               ("26.3", "26.3.0.117", ("1.0.9", None))):
            vm = {}
            for i, (k, modid) in enumerate((("e4all", "e4all"), ("voicechat", "voicechat"), ("automodpack", "automodpack"))):
                name = f"{k}-{mc}.jar"
                data = jar(modid, f"# {mc}")
                url = mr_url(i, name)
                self.blobs[url] = data
                vm[k] = {"channel": "beta" if k == "automodpack" else "release", "version_id": ("V" + str(i)) * 4, "version_number": "1.0",
                         "filename": name, "size": len(data), "sha512": hashlib.sha512(data).hexdigest(), "url": url}
            md = None
            if moddy:
                md = {"release": self.gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", moddy[0], mc),
                      "prerelease": self.gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", moddy[1], mc) if moddy[1] else None,
                      "unknown": None}
            wd = None
            if mc == "1.21.8":
                wd = {"isle": {"release": self.gh("jivinstev/Moddy-Worlds", "isle", "0.1.7", mc), "prerelease": None,
                               "unknown": None},
                      "arena": {"release": None, "prerelease": None, "unknown": None}}
            versions[mc] = {"neoforge": neo, "neoforge_from": "test", "mods": vm, "moddy": md, "worlds": wd}
        mods = {"e4all": {"name": "e4all", "modrinth": "e4all"},
                "voicechat": {"name": "Simple Voice Chat", "modrinth": "simple-voice-chat"},
                "automodpack": {"name": "AutoModpack", "modrinth": "automodpack", "version": "5.0.0-rc.7", "why": "F17"},
                "moddyfriends": {"name": "Moddy Friends", "github": B.FRIENDS_REPO, "enabled": False, "why": "F16"}}
        self.bundle = {"schema": 1, "id": "2026-12-02.1", "repositories": {"moddy": B.TRUSTED_REPOS[0],
                       "worlds": B.TRUSTED_REPOS[1]}, "mods": mods, "versions": versions,
                       "unsupported": {"1.21.9": "no AutoModpack 5.0.0-rc.7 build for NeoForge",
                                       "1.21.3": "no e4all build for NeoForge; no AutoModpack 5.0.0-rc.7 build for NeoForge"}}
        B.validate(self.bundle)
        self.bundle_dir = self.tmp / "bundles"
        self.bundle_dir.mkdir()
        (self.bundle_dir / "2026-12-02.1.json").write_text(B.dumps(self.bundle), encoding="utf-8")

    def make_interim(self, prerelease=True):
        """The fixture bundle as an interim one (F21): Moddy Friends enabled, pinned to this repository's release
        moddyfriends-0.1.0-mc1.21.8 (a pre-release), for 1.21.8 only; 1.21.1 and 26.3 unsupported. Rewrites its file."""
        b = self.bundle
        data = jar("moddyfriends", "# 0.1.0")
        tag, name = "moddyfriends-0.1.0-mc1.21.8", "moddyfriends-0.1.0+mc1.21.8.jar"
        url = f"https://github.com/{B.FRIENDS_REPO}/releases/download/{tag}/moddyfriends-0.1.0%2Bmc1.21.8.jar"
        self.blobs[url] = data
        self.friends_jar = (name, data)
        b["mods"]["moddyfriends"] = {"name": "Moddy Friends", "github": B.FRIENDS_REPO, "why": "F16, F21"}
        b["versions"]["1.21.8"]["mods"]["moddyfriends"] = {
            "tag": tag, "version_number": "0.1.0", "filename": name, "url": url, "size": len(data),
            "sha512": hashlib.sha512(data).hexdigest(), "prerelease": prerelease}
        for mc in ("1.21.1", "26.3"):
            del b["versions"][mc]
            b["unsupported"][mc] = "Moddy Friends is not released for this version yet"
        b["interim"] = "Moddy Friends 0.1.0 for 1.21.8 is a pre-release (F21)"
        B.validate(b)
        (self.bundle_dir / f"{b['id']}.json").write_text(B.dumps(b), encoding="utf-8")
        return b

    def make_solo(self):
        """The fixture bundle with Just Moddy recorded apart (#22): `solo` for every version with a full Moddy release
        (1.21.8 and 26.3, as `versions` pin them, or 26.3 alone after make_interim()) plus 1.21.10, which only Just
        Moddy offers (NeoForge 21.10.64, Moddy 1.0.9). Rewrites its file."""
        b = self.bundle
        solo = {mc: {"neoforge": v["neoforge"], "neoforge_from": "test", "moddy": v["moddy"]["release"]}
                for mc, v in b["versions"].items() if (v.get("moddy") or {}).get("release")}
        if "26.3" not in solo:
            solo["26.3"] = {"neoforge": "26.3.0.117", "neoforge_from": "test",
                            "moddy": self.gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", "1.0.9", "26.3")}
        solo["1.21.10"] = {"neoforge": "21.10.64", "neoforge_from": "test",
                           "moddy": self.gh("jivinstev/ModdyTheWishWatch", "moddingfromamod", "1.0.9", "1.21.10")}
        b["solo"] = solo
        b.setdefault("unsupported", {})["1.21.10"] = "Moddy Friends is not released for this version yet"
        B.validate(b)
        (self.bundle_dir / f"{b['id']}.json").write_text(B.dumps(b), encoding="utf-8")
        return b

    def gh(self, repo, series, ver, mc):
        asset = f"{series if series == 'moddingfromamod' else 'moddy' + series}-{ver}+mc{mc}.jar"
        tag = f"{series}-{ver}-mc{mc}"
        data = jar("moddingfromamod" if series == "moddingfromamod" else series, f"# {ver}")
        url = f"https://github.com/{repo}/releases/download/{tag}/{asset.replace('+', '%2B')}"
        self.blobs[url] = data
        return {"version": ver, "tag": tag, "asset": asset, "url": url, "sha256": hashlib.sha256(data).hexdigest(),
                "size": len(data), "sha256_source": "github-digest"}

    # the Net interface
    def get(self, url, headers=None):
        self.calls.append(url)
        if url not in self.blobs:
            raise OSError(f"no fixture for {url}")
        return self.blobs[url]

    def json(self, url):
        return json.loads(self.get(url).decode("utf-8"))

    def github_releases(self, repo):
        self.calls.append(f"releases:{repo}")
        return []

    def mojang_profile(self, name):
        self.calls.append(f"mojang:{name}")
        if self.mojang_down:
            raise OSError("unreachable")
        return self.accounts.get(name.lower())


class Case(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = pathlib.Path(self._td.name).resolve()
        self.w = World(self.tmp)
        self.log = []
        self.mc = self.tmp / "dot-minecraft"
        self.mc.mkdir()

    def tearDown(self):
        self._td.cleanup()

    def out(self):
        return "\n".join(self.log)

    def code(self, **over):
        inv = {"host": {"name": "ExamplePlayer", "uuid": UUID}, "mc": "1.21.8", "neo": "21.8.57",
               "bundle": "2026-12-02.1", "moddy": "1.0.9", "worlds": []}
        inv.update(over)
        return V.encode(inv)

