"""The paste line (bootstrap/install.sh, install.ps1), stamped by tools/release-bundle.py: it finds a Java 21+ in the
launch scripts' order (launchers/java-places.txt, written into every script by tools/java-places.py), checks the jar's
sha256 before anything runs, and opens the window with no command, runs the jar with one, and falls back to friends.py
only when there is no Java (with no command and no Java it says to play Minecraft once).

The POSIX cases run install.sh with a stand-in `java` (a shell script that records its arguments) placed where each
launcher keeps its Javas, and a PATH with no java on it. install.ps1 runs here only for the fallback, on Windows; the
Java installer's LauncherTest runs both bootstraps with a real Java on every system, and CI's desktop job pastes the
line for real.
"""
import hashlib, os, pathlib, shutil, subprocess, sys, tempfile, unittest, zipfile

import helpers
from test_bundle import load_tool

REL = load_tool("release-bundle")
PLACES = load_tool("java-places")
POSIX = os.name != "nt" and shutil.which("sh") is not None


def stub_jar(path, text="a stand-in jar"):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("README", text)
    return path


def path_without_java(tmp):
    """-> this PATH with no java on it: a folder that has a java is replaced (POSIX) by a folder of links to its other
    programs, or (Windows) left out."""
    out = []
    for n, d in enumerate(x for x in os.environ.get("PATH", "").split(os.pathsep) if x):
        java = os.path.join(d, "java.exe" if os.name == "nt" else "java")
        if not os.path.exists(java):
            out.append(d)
            continue
        if os.name == "nt":
            continue
        farm = pathlib.Path(tmp) / f"path-{n}"
        farm.mkdir(parents=True, exist_ok=True)
        for name in sorted(os.listdir(d)):
            src = os.path.join(d, name)
            if name != "java" and os.path.isfile(src) and os.access(src, os.X_OK):
                os.symlink(src, farm / name)
        out.append(str(farm))
    return os.pathsep.join(out)


class JavaPlaces(unittest.TestCase):
    def test_every_script_carries_the_current_order(self):
        r = PLACES.render()
        self.assertEqual([rel for rel, (old, new) in r.items() if old != new], [],
                         "run python3 tools/java-places.py")
        self.assertEqual(PLACES.main(["--check"]), 0)

    def test_the_minecraft_launcher_comes_first_on_every_system(self):
        ps = PLACES.places((PLACES.ROOT / PLACES.PLACES).read_text(encoding="utf-8"))
        for system in PLACES.SYSTEMS:
            mine = [p for p in ps if p[0] == system]
            self.assertTrue(mine[0][1].startswith("the Minecraft Launcher"), system)
            self.assertIn("Prism Launcher", [p[1] for p in mine])

    def test_a_changed_order_makes_the_scripts_stale(self):
        with tempfile.TemporaryDirectory() as td:
            root = pathlib.Path(td)
            for rel in (PLACES.PLACES, PLACES.SH_FRAGMENT, PLACES.CMD_TARGET, PLACES.PS_TARGET) + PLACES.SH_TARGETS:
                (root / rel).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(PLACES.ROOT / rel, root / rel)
            p = root / PLACES.PLACES
            lines = p.read_text(encoding="utf-8").splitlines(True)
            linux = [i for i, l in enumerate(lines) if l.startswith("linux\t")]
            lines[linux[0]], lines[linux[1]] = lines[linux[1]], lines[linux[0]]        # Prism before Minecraft
            p.write_text("".join(lines), encoding="utf-8")
            r = PLACES.render(root)
            stale = sorted(rel for rel, (old, new) in r.items() if old != new)
            self.assertEqual(stale, sorted(PLACES.SH_TARGETS))

    def test_a_bad_line_is_refused(self):
        for bad in ("linux\tx", "plan9\tx\tHOME/a", "linux\tx\tAPPDATA/a", 'linux\tx"y\tHOME/a'):
            with self.assertRaises(PLACES.Bad, msg=bad):
                PLACES.places(bad + "\nwindows\ta\tHOME/a\nmacos\ta\tHOME/a\nlinux\ta\tHOME/a\n")


@unittest.skipUnless(POSIX, "install.sh is the macOS/Linux bootstrap")
class PasteLineSh(unittest.TestCase):
    """install.sh with a stand-in java: what it runs, and what it refuses to run."""

    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = pathlib.Path(self._td.name).resolve()
        self.jar = stub_jar(self.tmp / "release.jar")
        self.out = self.tmp / "out"
        REL.build(self.out, "v0.0.1", jar=self.jar)
        self.home = self.tmp / "home"
        self.rec = self.tmp / "rec.txt"
        self.path = path_without_java(self.tmp)

    def tearDown(self):
        self._td.cleanup()

    def java(self, rel, version="21.0.7"):
        """A stand-in Java home at HOME/rel: bin/java records its arguments, and the release file says `version`."""
        h = self.home / rel
        (h / "bin").mkdir(parents=True)
        (h / "bin" / "java").write_text('#!/bin/sh\nprintf \'%s\\n\' "$@" > "$MODDY_TEST_REC"\nexit 7\n', encoding="utf-8")
        (h / "bin" / "java").chmod(0o755)
        (h / "release").write_text(f'JAVA_VERSION="{version}"\n', encoding="utf-8")
        return h

    def run_sh(self, *args, uname="Linux", jar=None, extra=None):
        env = {k: v for k, v in os.environ.items() if k not in ("JAVA_HOME", "XDG_DATA_HOME")}
        env.update({"HOME": str(self.home), "PATH": self.path, "MODDY_FRIENDS_HOME": str(self.home / ".moddy-friends"),
                    "MODDY_FRIENDS_JAR": str(jar or self.jar), "MODDY_FRIENDS_TEST_UNAME": uname,
                    "MODDY_TEST_REC": str(self.rec)})
        env.update(extra or {})
        return subprocess.run(["sh", str(self.out / "install.sh"), *args], env=env, capture_output=True, text=True,
                              encoding="utf-8", stdin=subprocess.DEVNULL)

    def recorded(self):
        return self.rec.read_text(encoding="utf-8").splitlines() if self.rec.exists() else None

    def cached_jar(self):
        return self.home / ".moddy-friends" / "installer" / "v0.0.1" / "moddy-friends.jar"

    def test_no_command_opens_the_window_with_the_checked_jar(self):
        self.java(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta")
        r = self.run_sh()
        self.assertEqual(r.returncode, 7, r.stderr)                  # exec: the window's own exit code
        self.assertEqual(self.recorded(), ["-jar", str(self.cached_jar())])
        self.assertEqual(self.cached_jar().read_bytes(), self.jar.read_bytes())
        self.assertIn("Opening the Moddy Friends window", r.stdout)

    def test_on_a_mac_the_dock_says_moddy_friends(self):
        self.java("Library/Application Support/minecraft/runtime/java-runtime-delta/mac-os-arm64/java-runtime-delta/"
                  "jre.bundle/Contents/Home")                        # the Launcher's real layout: six folders down
        r = self.run_sh(uname="Darwin")
        self.assertEqual(r.returncode, 7, r.stderr)
        self.assertEqual(self.recorded(), ["-Xdock:name=Moddy Friends", "-Dapple.awt.application.name=Moddy Friends",
                                           "-jar", str(self.cached_jar())])

    def test_a_command_runs_the_jar(self):
        self.java(".minecraft/runtime/java-runtime-gamma/linux/java-runtime-gamma")
        r = self.run_sh("join", "CODE", "--yes")
        self.assertEqual(r.returncode, 7, r.stderr)
        self.assertEqual(self.recorded(), ["-jar", str(self.cached_jar()), "join", "CODE", "--yes"])
        self.assertFalse((self.cached_jar().parent / "friends.py").exists())     # the Python installer stays away

    def test_a_wrong_jar_is_refused_before_anything_runs(self):
        self.java(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta")
        other = stub_jar(self.tmp / "other.jar", "not this release's jar")
        r = self.run_sh(jar=other)
        self.assertEqual(r.returncode, 1)
        self.assertIn("is not this release's", r.stderr)
        self.assertIn("nothing was run", r.stderr)
        self.assertIsNone(self.recorded())
        self.assertFalse(self.cached_jar().exists())
        self.assertEqual([p.name for p in self.cached_jar().parent.iterdir()], [])

    def test_a_changed_cached_jar_is_fetched_again(self):
        self.java(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta")
        self.cached_jar().parent.mkdir(parents=True)
        self.cached_jar().write_bytes(b"PK tampered")
        r = self.run_sh("friends", "list")
        self.assertEqual(r.returncode, 7, r.stderr)
        self.assertEqual(self.cached_jar().read_bytes(), self.jar.read_bytes())

    def test_the_search_order_and_an_old_java_skipped(self):
        mc = self.java(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta")
        self.java(".local/share/PrismLauncher/java/jdk-17", "17.0.2")
        jh = self.java("jdk-25", "25.0.1")
        which = {"MODDY_FRIENDS_WHICH_JAVA": "1", "JAVA_HOME": str(jh)}
        r = self.run_sh(extra=which)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(r.stdout.strip(), f"{mc}/bin/java (the Minecraft Launcher)")
        shutil.rmtree(mc)
        r = self.run_sh(extra=which)
        self.assertEqual(r.stdout.strip(), f"{jh}/bin/java (JAVA_HOME)")            # Prism's Java 17 is too old
        prism = self.java(".local/share/PrismLauncher/java/jdk-21", "21.0.5")
        r = self.run_sh(extra=which)
        self.assertEqual(r.stdout.strip(), f"{prism}/bin/java (Prism Launcher)")

    def test_no_java_and_no_command_says_to_play_minecraft_once(self):
        r = self.run_sh()
        self.assertEqual(r.returncode, 1)
        self.assertEqual(r.stdout, "")
        lines = r.stderr.strip().splitlines()
        self.assertEqual(len(lines), 1, r.stderr)
        self.assertIn("open the Minecraft Launcher and play Minecraft once", lines[0])
        self.assertFalse((self.home / ".moddy-friends").exists())                  # nothing was downloaded

    def test_no_java_and_a_command_falls_back_to_friends_py(self):
        code = helpers.V.encode({"host": {"name": "ExamplePlayer", "uuid": helpers.UUID}, "mc": "1.21.8",
                                 "neo": "21.8.57", "bundle": "2026-12-02.1", "moddy": None, "worlds": []})
        py_dir = pathlib.Path(sys.executable).resolve().parent
        if not (py_dir / "java").exists():                          # this Python first, as long as no java comes too
            self.path = str(py_dir) + os.pathsep + self.path
        r = self.run_sh("invite", "--decode", code,
                        extra={"MODDY_FRIENDS_ZIP": str(self.out / "moddy-friends.zip")})
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn('"ExamplePlayer"', r.stdout)
        self.assertTrue((self.home / ".moddy-friends" / "installer" / "v0.0.1" / "friends.py").is_file())
        self.assertIsNone(self.recorded())

    def test_a_release_without_a_jar_keeps_the_python_installer(self):
        out = self.tmp / "nojar"
        REL.build(out, "v0.0.1")
        self.assertIn('JAR_SHA=""', (out / "install.sh").read_text(encoding="utf-8"))
        self.java(".minecraft/runtime/java-runtime-delta/linux/java-runtime-delta")
        self.out = out
        r = self.run_sh()
        self.assertEqual(r.returncode, 1)
        self.assertIsNone(self.recorded())


@unittest.skipUnless(os.name == "nt" and shutil.which("powershell"), "install.ps1 is the Windows bootstrap")
class PasteLinePs1(unittest.TestCase):
    """install.ps1 with no Java: a command falls back to friends.py, and no command says to play Minecraft once."""

    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = pathlib.Path(self._td.name).resolve()
        self.jar = stub_jar(self.tmp / "release.jar")
        self.out = self.tmp / "out"
        REL.build(self.out, "v0.0.1", jar=self.jar)
        self.home = self.tmp / "home"

    def tearDown(self):
        self._td.cleanup()

    def run_ps(self, *args):
        # PSModulePath: CI runs this under PowerShell 7, whose module path hides Windows PowerShell's own modules
        env = {k: v for k, v in os.environ.items() if k.upper() not in ("JAVA_HOME", "PSMODULEPATH")}
        env.update({"USERPROFILE": str(self.home), "APPDATA": str(self.home / "AppData" / "Roaming"),
                    "LOCALAPPDATA": str(self.home / "AppData" / "Local"), "PATH": path_without_java(self.tmp),
                    "MODDY_FRIENDS_ZIP": str(self.out / "moddy-friends.zip"), "MODDY_FRIENDS_JAR": str(self.jar)})
        script = str(self.out / "install.ps1").replace("'", "''")
        argv = " ".join("'" + a.replace("'", "''") + "'" for a in args)
        cmd = (f"& ([scriptblock]::Create([IO.File]::ReadAllText('{script}'))) {argv}; "
               "exit $global:LASTEXITCODE")
        return subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", cmd], env=env,
                              capture_output=True, text=True, encoding="utf-8", errors="replace",
                              stdin=subprocess.DEVNULL)

    def test_no_java_and_no_command_says_to_play_minecraft_once(self):
        r = self.run_ps()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("open the Minecraft Launcher and play Minecraft once", r.stdout)
        self.assertFalse((self.home / "AppData" / "Local" / "moddy-friends").exists())

    def test_no_java_and_a_command_falls_back_to_friends_py(self):
        code = helpers.V.encode({"host": {"name": "ExamplePlayer", "uuid": helpers.UUID}, "mc": "1.21.8",
                                 "neo": "21.8.57", "bundle": "2026-12-02.1", "moddy": None, "worlds": []})
        r = self.run_ps("invite", "--decode", code)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertIn('"ExamplePlayer"', r.stdout)
        inst = self.home / "AppData" / "Local" / "moddy-friends" / "installer" / "v0.0.1"
        self.assertTrue((inst / "friends.py").is_file())
        self.assertFalse((inst / "moddy-friends.jar").exists())


class Stamp(unittest.TestCase):
    def test_both_bootstraps_carry_the_jar_sha(self):
        with tempfile.TemporaryDirectory() as td:
            t = pathlib.Path(td)
            jar = stub_jar(t / "j.jar")
            sums = REL.build(t / "o", "v0.0.1", jar=jar)
            sha = hashlib.sha256(jar.read_bytes()).hexdigest()
            self.assertEqual(sums["moddy-friends.jar"], sha)
            sh = (t / "o" / "install.sh").read_text(encoding="utf-8")
            ps = (t / "o" / "install.ps1").read_text(encoding="utf-8")
            self.assertIn(f'JAR_SHA="{sha}"', sh)
            self.assertIn(f"$JarSha = '{sha}'", ps)
            self.assertIn(f'SHA="{sums["moddy-friends.zip"]}"', sh)
            for text in (sh, ps):
                self.assertNotIn("@JAR_SHA@", text)
                self.assertNotIn("@SHA@", text)


if __name__ == "__main__":
    unittest.main()
