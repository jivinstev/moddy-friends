"""tools/release-bundle.py: a deterministic zip, stamped bootstraps, every bundle published; and install.sh running
the zip it was stamped with (and refusing one it was not)."""
import hashlib, os, pathlib, shutil, subprocess, sys, tempfile, unittest, zipfile

import helpers
from test_bundle import load_tool

REL = load_tool("release-bundle")


class Release(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = pathlib.Path(self._td.name).resolve()

    def tearDown(self):
        self._td.cleanup()

    def test_deterministic_and_stamped(self):
        a = REL.build(self.tmp / "a", "friends-v7")
        b = REL.build(self.tmp / "b", "friends-v7")
        self.assertEqual(a, b)
        z = zipfile.ZipFile(self.tmp / "a" / "moddy-friends.zip")
        names = z.namelist()
        for n in ("friends.py", "LICENSE", "THIRD_PARTY.md", "moddy_friends/core.py", "vendor/mmvu/player-install.py",
                  "vendor/mmvu/LICENSE"):
            self.assertIn(n, names)
        self.assertFalse([n for n in names if n.startswith("tests/") or "__pycache__" in n])
        self.assertTrue([n for n in names if n.startswith("bundles/")])
        sh = (self.tmp / "a" / "install.sh").read_text(encoding="utf-8")
        self.assertIn('TAG="friends-v7"', sh)
        self.assertIn(f'SHA="{a["moddy-friends.zip"]}"', sh)
        self.assertNotIn("@PYTHON_PINS@", sh)
        ps = (self.tmp / "a" / "install.ps1").read_text(encoding="utf-8")
        self.assertIn("$Tag = 'friends-v7'", ps)
        for bid in helpers.B.local_ids():
            self.assertIn(f"bundle-{bid}.json", a)
        sums = (self.tmp / "a" / "SHA256SUMS").read_text(encoding="utf-8")
        self.assertIn(hashlib.sha256((self.tmp / "a" / "moddy-friends.zip").read_bytes()).hexdigest(), sums)

    def test_a_bad_tag_is_refused(self):
        with self.assertRaises(helpers.PI.Refuse):
            REL.build(self.tmp / "x", "v1")

    @unittest.skipIf(os.name == "nt" or not shutil.which("sh"), "install.sh is the macOS/Linux bootstrap")
    def test_install_sh_runs_the_stamped_zip_and_refuses_another(self):
        REL.build(self.tmp / "out", "friends-v1")
        code = helpers.V.encode({"host": {"name": "ExamplePlayer", "uuid": helpers.UUID}, "mc": "1.21.8",
                                 "neo": "21.8.57", "bundle": "2026-12-02.1", "moddy": None, "worlds": []})
        py_dir = pathlib.Path(sys.executable).resolve().parent
        env = {**os.environ, "MODDY_FRIENDS_ZIP": str(self.tmp / "out" / "moddy-friends.zip"),
               "MODDY_FRIENDS_HOME": str(self.tmp / "home"), "PATH": f"{py_dir}{os.pathsep}{os.environ.get('PATH', '')}"}
        r = subprocess.run(["sh", str(self.tmp / "out" / "install.sh"), "invite", "--decode", code], env=env,
                           capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn('"ExamplePlayer"', r.stdout)
        self.assertTrue((self.tmp / "home" / "installer" / "friends-v1" / "friends.py").is_file())
        other = self.tmp / "other.zip"
        other.write_bytes(b"not the release")
        env2 = {**env, "MODDY_FRIENDS_ZIP": str(other), "MODDY_FRIENDS_HOME": str(self.tmp / "home2")}
        r = subprocess.run(["sh", str(self.tmp / "out" / "install.sh"), "invite", "--decode", code], env=env2,
                           capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(r.returncode, 1)
        self.assertIn("nothing was installed", r.stderr)


if __name__ == "__main__":
    unittest.main()
