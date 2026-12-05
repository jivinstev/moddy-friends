"""tools/release-bundle.py: deterministic downloads, stamped bootstraps, every bundle published."""
import hashlib, pathlib, stat, tarfile, tempfile, unittest, zipfile

import helpers
from test_bundle import load_tool

REL = load_tool("release-bundle")


class Release(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = pathlib.Path(self._td.name).resolve()

    def tearDown(self):
        self._td.cleanup()

    def jar(self):
        jar = self.tmp / "moddy-friends.jar"
        jar.write_bytes(b"PK\x03\x04 a stand-in jar")
        return jar

    def test_stamped_and_every_bundle_published(self):
        a = REL.build(self.tmp / "a", "friends-v7", self.jar())
        sh = (self.tmp / "a" / "install.sh").read_text(encoding="utf-8")
        self.assertIn('TAG="friends-v7"', sh)
        self.assertIn(f'JAR_SHA="{a["moddy-friends.jar"]}"', sh)
        ps = (self.tmp / "a" / "install.ps1").read_text(encoding="utf-8")
        self.assertIn("$Tag = 'friends-v7'", ps)
        for bid in helpers.B.local_ids():
            self.assertIn(f"bundle-{bid}.json", a)
        self.assertNotIn("moddy-friends.zip", a)                    # the Python installer is not published (F22)
        self.assertFalse((self.tmp / "a" / "moddy-friends.zip").exists())

    def test_a_bad_tag_is_refused(self):
        for bad in ("v1", "1.0.0", "v1.0", "v1.0.0/x", "friends-1"):
            with self.assertRaises(REL.Refuse, msg=bad):
                REL.build(self.tmp / "x", bad, self.jar())

    def test_the_windowed_installer_downloads(self):
        jar = self.jar()
        a = REL.build(self.tmp / "a", "v0.1.0", jar)
        b = REL.build(self.tmp / "b", "v0.1.0", jar)
        self.assertEqual(a, b)                                      # byte for byte the same, for the same inputs
        out = self.tmp / "a"
        for name in ("moddy-friends.jar", "Moddy-Friends-Windows.zip", "Moddy-Friends-macOS.zip",
                     "Moddy-Friends-Linux.tar.gz", "install.sh", "install.ps1", "SHA256SUMS"):
            self.assertTrue((out / name).is_file(), name)
        self.assertIn('TAG="v0.1.0"', (out / "install.sh").read_text(encoding="utf-8"))
        sums = dict(reversed(line.split("  ", 1)) for line in
                    (out / "SHA256SUMS").read_text(encoding="utf-8").splitlines())
        for name, sha in sums.items():
            self.assertEqual(hashlib.sha256((out / name).read_bytes()).hexdigest(), sha, name)
        self.assertEqual(set(sums), {p.name for p in out.iterdir()} - {"SHA256SUMS"})

        def zmode(z, n):
            return (z.getinfo(n).external_attr >> 16) & 0o777
        w = zipfile.ZipFile(out / "Moddy-Friends-Windows.zip")
        self.assertEqual(sorted(w.namelist()), ["Moddy Friends/Moddy Friends.cmd", "Moddy Friends/moddy-friends.jar"])
        cmd = w.read("Moddy Friends/Moddy Friends.cmd")
        self.assertIn(b"\r\n", cmd)
        self.assertNotIn(b"\r\r", cmd)
        self.assertEqual(cmd.count(b"\n"), cmd.count(b"\r\n"))
        self.assertEqual(w.read("Moddy Friends/moddy-friends.jar"), jar.read_bytes())
        m = zipfile.ZipFile(out / "Moddy-Friends-macOS.zip")
        self.assertEqual(sorted(m.namelist()), ["Moddy Friends/Moddy Friends.command", "Moddy Friends/moddy-friends.jar",
                                                "Moddy Friends/moddy-friends.sh"])
        self.assertEqual(zmode(m, "Moddy Friends/Moddy Friends.command"), 0o755)
        self.assertEqual(zmode(m, "Moddy Friends/moddy-friends.sh"), 0o755)
        self.assertEqual(zmode(m, "Moddy Friends/moddy-friends.jar"), 0o644)
        self.assertNotIn(b"\r", m.read("Moddy Friends/Moddy Friends.command"))
        self.assertEqual({i.date_time for i in m.infolist()}, {(2020, 1, 1, 0, 0, 0)})
        with tarfile.open(out / "Moddy-Friends-Linux.tar.gz") as t:
            got = {i.name: i for i in t.getmembers()}
            self.assertEqual(sorted(got), ["Moddy Friends", "Moddy Friends/moddy-friends.jar", "Moddy Friends/moddy-friends.sh"])
            self.assertTrue(got["Moddy Friends/moddy-friends.sh"].mode & stat.S_IXUSR)
            self.assertNotIn(b"\r", t.extractfile("Moddy Friends/moddy-friends.sh").read())
            self.assertEqual({i.mtime for i in got.values()}, {REL.TAR_TIME})
            self.assertEqual({(i.uid, i.gid, i.uname) for i in got.values()}, {(0, 0, "")})

    def test_a_file_that_is_not_a_jar_is_refused(self):
        bad = self.tmp / "x.jar"
        bad.write_bytes(b"not a jar")
        with self.assertRaises(REL.Refuse):
            REL.build(self.tmp / "x", "v0.1.0", bad)


if __name__ == "__main__":
    unittest.main()
