"""The Python installer, run by the Java tests against the same fixtures: proves the two tools read and repair each
other's installs (InteropTest.java).

    python3 -I java/test/py_interop.py FIXTURES.json friends.py-arguments...

FIXTURES.json: {"blobs": {url: file}, "accounts": {lowercase name: {"id", "name"}}, "bundle_dir": dir, "roots":
[[launcher, dir], ...]}. Downloads come from the files, Mojang's lookup from "accounts", NeoForge is not installed (the
game step is a stand-in naming the version, as tests/test_guest.py does). Exit status and output are friends.py's.
"""
import json, pathlib, sys

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(ROOT))

import friends  # noqa: E402
from moddy_friends import core, invite, state  # noqa: E402
from moddy_friends.mmvu import PI  # noqa: E402


class FileNet:
    def __init__(self, fx):
        self.fx = fx

    def get(self, url, headers=None):
        p = self.fx["blobs"].get(url)
        if p is None:
            raise OSError(f"no fixture for {url}")
        return pathlib.Path(p).read_bytes()

    def json(self, url):
        return json.loads(self.get(url).decode("utf-8"))

    def github_releases(self, repo):
        return []

    def modrinth(self, path, body=None):
        return {} if path == "version_files" else []      # Modrinth knows none of the fixtures' jars

    def mojang_profile(self, name):
        return self.fx["accounts"].get(name.lower())


def main():
    fx = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    a = friends.make_parser().parse_args(sys.argv[2:])
    kw = {"bundle_dir": pathlib.Path(fx["bundle_dir"]), "roots": [tuple(r) for r in fx.get("roots", [])],
          "game": lambda net, plat, mcdir, mc, neo, dry, log: f"neoforge-{neo}"}
    try:
        return friends.run(a, net=FileNet(fx), ask=PI.Ask(True), log=print, **kw)
    except (core.Refuse, invite.BadInvite, state.BadState) as e:
        print(f"moddy-friends: {e}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
