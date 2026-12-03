"""Every network read the installer makes, in one object, so the tests can put fixtures in its place.

Hosts: api.github.com and github.com (this installer's bundles, Moddy's releases), cdn.modrinth.com (the bundle's
mods and the host's other mods), api.modrinth.com (the host's other mods looked up by hash, and the guest's resolved by
version id: F12), api.mojang.com (the host's name -> id), and, through the vendored player-install code, Mojang's game files,
the Launcher's Java runtime and maven.neoforged.net (NeoForge's installer). GITHUB_TOKEN, when set, is sent to
api.github.com only, and never written anywhere.
"""
import json, os, shutil, subprocess, urllib.error, urllib.parse, urllib.request

from .mmvu import RI

UA = "moddy-friends"
MODRINTH_API = "https://api.modrinth.com/v2/"


class Net:
    def __init__(self):
        self._mem = {}

    def get(self, url, headers=None):
        return RI.http_get(url, {"User-Agent": UA, **(headers or {})})

    def json(self, url):
        if url not in self._mem:
            self._mem[url] = json.loads(self.get(url).decode("utf-8"))
        return self._mem[url]

    def github_api(self, path):
        h = {"Accept": "application/vnd.github+json"}
        tok = os.environ.get("GITHUB_TOKEN")
        if tok:
            h["Authorization"] = f"Bearer {tok}"
        return json.loads(self.get("https://api.github.com/" + path.lstrip("/"), h).decode("utf-8"))

    def github_releases(self, repo):
        out, page = [], 1
        while True:
            got = self.github_api(f"repos/{repo}/releases?per_page=100&page={page}")
            out += got
            if len(got) < 100:
                return out
            page += 1

    def modrinth(self, path, body=None):
        """Modrinth's API (api.modrinth.com/v2/<path>): a GET, or a POST of `body` as JSON. -> the parsed answer.
        Raises OSError (or ValueError for an answer that is not JSON) on trouble."""
        url = MODRINTH_API + path.lstrip("/")
        if body is None:
            return json.loads(self.get(url).decode("utf-8"))
        return json.loads(post_json(url, body).decode("utf-8"))

    def mojang_profile(self, name):
        """-> {"id", "name"} for a Java account name, or None when there is no such account. Network trouble raises
        OSError (a different answer from "no such account")."""
        url = "https://api.mojang.com/users/profiles/minecraft/" + urllib.parse.quote(name)
        try:
            raw = self.get(url)
        except urllib.error.HTTPError as e:
            if e.code in (204, 404):
                return None
            raise OSError(f"Mojang answered HTTP {e.code}")
        if not raw.strip():
            return None
        d = json.loads(raw.decode("utf-8"))
        return d if isinstance(d, dict) and d.get("id") else None


def post_json(url, body, timeout=60):
    """POST `body` as JSON to `url`; -> the answer's bytes. Falls back to the system curl when python.org's macOS Python
    has no CA certificates (as the vendored http_get does)."""
    data = json.dumps(body, separators=(",", ":")).encode("utf-8")
    h = {"User-Agent": UA, "Content-Type": "application/json", "Accept": "application/json"}
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method="POST"), timeout=timeout) as r:
            return r.read()
    except urllib.error.URLError as e:
        if "CERTIFICATE_VERIFY_FAILED" not in str(getattr(e, "reason", e)) or not shutil.which("curl"):
            raise
        cmd = ["curl", "-fsSL", "--max-time", str(timeout), "-X", "POST", "--data-binary", "@-"]
        for k, v in h.items():
            cmd += ["-H", f"{k}: {v}"]
        r = subprocess.run(cmd + [url], input=data, capture_output=True)
        if r.returncode:
            raise urllib.error.URLError(f"curl exit {r.returncode}")
        return r.stdout
