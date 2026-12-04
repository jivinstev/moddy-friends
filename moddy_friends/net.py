"""Every network read the installer makes, in one object, so the tests can put fixtures in its place.

Hosts: api.github.com and github.com (this installer's bundles, Moddy's releases), cdn.modrinth.com (the bundle's
mods), api.mojang.com (a Java name -> its account id), and, through the vendored player-install code, Mojang's game files,
the Launcher's Java runtime and maven.neoforged.net (NeoForge's installer). GITHUB_TOKEN, when set, is sent to
api.github.com only, and never written anywhere.
"""
import json, os, urllib.error, urllib.parse

from .mmvu import RI

UA = "moddy-friends"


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


