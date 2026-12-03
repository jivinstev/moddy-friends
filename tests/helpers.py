"""Fixtures shared by the tests: fake mod jars, a fake bundle that pins them, a fake network, fake instances."""
import hashlib, io, json, pathlib, sqlite3, sys, tempfile, unittest, urllib.parse, zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import friends  # noqa: E402
from moddy_friends import bundle as B, invite as V  # noqa: E402
from moddy_friends.mmvu import PI  # noqa: E402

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
        self.mr_versions = {}           # Modrinth: version id -> version object
        self.mr_projects = {}           # project id -> project object
        self.modrinth_down = False
        mods, versions = {}, {}
        for mc, neo, moddy in (("1.21.1", "21.1.268", None), ("1.21.8", "21.8.57", ("1.0.9", "1.0.16")),
                               ("26.3", "26.3.0.117", ("1.0.9", None))):
            vm = {}
            for i, (k, modid) in enumerate((("essential", "essential"), ("voicechat", "voicechat"))):
                name = f"{k}-{mc}.jar"
                data = jar(modid, f"# {mc}")
                url = mr_url(i, name)
                self.blobs[url] = data
                vm[k] = {"channel": "release", "version_id": ("V" + str(i)) * 4, "version_number": "1.0",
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
        mods = {"essential": {"name": "Essential", "modrinth": "essential"},
                "voicechat": {"name": "Simple Voice Chat", "modrinth": "simple-voice-chat"},
                "automodpack": {"name": "AutoModpack", "modrinth": "automodpack", "enabled": False, "why": "F3"}}
        self.bundle = {"schema": 1, "id": "2026-12-02.1", "repositories": {"moddy": B.TRUSTED_REPOS[0],
                       "worlds": B.TRUSTED_REPOS[1]}, "mods": mods, "versions": versions,
                       "unsupported": {"1.21.10": "no Essential build for NeoForge",
                                       "1.21.3": "only an older Essential version (1.4.1.1)"}}
        B.validate(self.bundle)
        self.bundle_dir = self.tmp / "bundles"
        self.bundle_dir.mkdir()
        (self.bundle_dir / "2026-12-02.1.json").write_text(B.dumps(self.bundle), encoding="utf-8")

    def gh(self, repo, series, ver, mc):
        asset = f"{series if series == 'moddingfromamod' else 'moddy' + series}-{ver}+mc{mc}.jar"
        tag = f"{series}-{ver}-mc{mc}"
        data = jar("moddingfromamod" if series == "moddingfromamod" else series, f"# {ver}")
        url = f"https://github.com/{repo}/releases/download/{tag}/{asset.replace('+', '%2B')}"
        self.blobs[url] = data
        return {"version": ver, "tag": tag, "asset": asset, "url": url, "sha256": hashlib.sha256(data).hexdigest(),
                "size": len(data), "sha256_source": "github-digest"}

    def add_mod(self, n, modid, mc="1.21.8", title=None, client_side="required", loaders=("neoforge",),
                display=None, deps=(), filename=None):
        """A mod on the fake Modrinth: project PRJ<n>, version VER<n> (both 8 characters), one primary file. -> the
        jar's bytes (also at its CDN URL)."""
        pid, vid = f"PRJ{n:05d}", f"VER{n:05d}"
        data = jar(modid, f'displayName="{display}"\n' if display else "")
        name = filename or f"{modid}-{n}.jar"
        url = f"https://cdn.modrinth.com/data/{pid}/versions/{vid}/{urllib.parse.quote(name)}"
        self.blobs[url] = data
        self.mr_projects[pid] = {"id": pid, "title": title or modid.title(), "client_side": client_side}
        self.mr_versions[vid] = {"id": vid, "project_id": pid, "name": f"{modid} 1.0", "loaders": list(loaders),
                                 "game_versions": [mc], "dependencies": [dict(d) for d in deps],
                                 "files": [{"url": url, "filename": name, "primary": True, "size": len(data),
                                            "hashes": {"sha512": hashlib.sha512(data).hexdigest(),
                                                       "sha1": hashlib.sha1(data).hexdigest()}}]}
        return data

    def modrinth(self, path, body=None):
        self.calls.append("modrinth:" + path.split("?")[0])
        if self.modrinth_down:
            raise OSError("api.modrinth.com unreachable")
        if path == "version_files":
            assert body["algorithm"] == "sha512"
            out = {}
            for v in self.mr_versions.values():
                for f in v["files"]:
                    if f["hashes"]["sha512"] in body["hashes"]:
                        out[f["hashes"]["sha512"]] = json.loads(json.dumps(v))
            return out
        base, _, q = path.partition("?ids=")
        ids = json.loads(urllib.parse.unquote(q))
        src = {"versions": self.mr_versions, "projects": self.mr_projects}[base]
        return [json.loads(json.dumps(src[i])) for i in ids if i in src]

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

    def run_cli(self, argv, **kw):
        a = friends.make_parser().parse_args(argv)
        kw.setdefault("bundle_dir", self.w.bundle_dir)
        return friends.run(a, net=self.w, ask=PI.Ask(True, out=self.log.append), log=self.log.append, **kw)

    def code(self, **over):
        inv = {"host": {"name": "ExamplePlayer", "uuid": UUID}, "mc": "1.21.8", "neo": "21.8.57",
               "bundle": "2026-12-02.1", "moddy": "1.0.9", "worlds": []}
        inv.update(over)
        return V.encode(inv)


# ── instance fixtures ──────────────────────────────────────────────────────────────────────────────────────────────
def curseforge(root, name, mc, neo):
    d = pathlib.Path(root) / name
    (d / "mods").mkdir(parents=True)
    (d / "minecraftinstance.json").write_text(json.dumps({"name": name, "gameVersion": mc, "baseModLoader": {
        "name": f"neoforge-{neo}", "minecraftVersion": mc}}), encoding="utf-8")
    return d


def prism(root, name, mc, neo):
    d = pathlib.Path(root) / name
    (d / ".minecraft" / "mods").mkdir(parents=True)
    (d / "mmc-pack.json").write_text(json.dumps({"components": [{"uid": "net.minecraft", "version": mc},
                                                                {"uid": "net.neoforged", "version": neo}]}), encoding="utf-8")
    (d / "instance.cfg").write_text(f"InstanceType=OneSix\nname={name}\n", encoding="utf-8")
    return d


def modrinth_json(root, name, mc, neo):
    d = pathlib.Path(root) / name
    (d / "mods").mkdir(parents=True)
    (d / "profile.json").write_text(json.dumps({"metadata": {"name": name, "game_version": mc, "loader": "neoforge",
                                                             "loader_version": {"id": neo}}}), encoding="utf-8")
    return d


def modrinth_db(app, name, mc, neo):
    app = pathlib.Path(app)
    d = app / "profiles" / name
    (d / "mods").mkdir(parents=True)
    con = sqlite3.connect(str(app / "app.db"))
    con.execute("CREATE TABLE IF NOT EXISTS profiles (path TEXT PRIMARY KEY, install_stage TEXT, name TEXT, "
                "game_version TEXT, mod_loader TEXT, mod_loader_version TEXT)")
    con.execute("INSERT INTO profiles VALUES (?, 'installed', ?, ?, 'neoforge', ?)", (name, name, mc, neo))
    con.commit()
    con.close()
    return d
