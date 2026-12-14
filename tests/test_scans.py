"""The commit-time and CI guardrails: tools/secret-scan.py, tools/leak-scan.py, tools/licence-scan.py,
tools/bundle-check.py and tools/git-hooks/. Adapted from the Moddy core's tests for the same tools.

Each rule is driven RED (a planted leak is found) and GREEN (its look-alike is not): a scan that finds nothing proves
nothing until it has been seen to find something. Every fake credential, address and licence line is assembled at run
time, so this file is not itself something the scans would report.
"""
import base64
import contextlib
import hashlib
import io
import os
import pathlib
import shutil
import stat
import subprocess
import time
import sys
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"


def load(name):
    """Exec a tool's source (their names have hyphens; exec also never runs stale bytecode)."""
    path = TOOLS / name
    ns = {"__name__": "_" + name.replace("-", "_").replace(".", "_"), "__file__": str(path)}
    exec(compile(path.read_text(encoding="utf-8"), str(path), "exec"), ns)
    return ns


SP = load("secret_patterns.py")
SS = load("secret-scan.py")
LS = load("leak-scan.py")
LIC = load("licence-scan.py")
BC = load("bundle-check.py")


def rnd(n, seed="s"):
    """N random-looking alphanumerics: what a provider mints."""
    alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789"
    out, i = "", 0
    while len(out) < n:
        for b in hashlib.sha256(f"{seed}{i}".encode("utf-8")).digest():
            out += alphabet[b % len(alphabet)]
        i += 1
    return out[:n]


GH_TOKEN = "gh" + "p_" + rnd(36)
IP = ".".join(["34", "12", "200", "7"])
EMAIL = "someone.real" + "@" + "gmail.com"
GPL_LINE = "# This program is free software; see the GNU " + "General Public License, version 3."
GPL_ID = "# SPDX-License-Identifier: " + "GPL" + "-3.0-or-later"


def git(repo, *args, check=True):
    return subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "core.autocrlf=false",
                           "-c", "commit.gpgsign=false", "-C", str(repo), *args],
                          capture_output=True, check=check)


class Repo:
    """A scratch git repository."""

    def __init__(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name).resolve()
        git(self.root, "init", "-q")
        # no background gc or maintenance: it writes .git/objects/maintenance.lock while close() deletes the folder
        git(self.root, "config", "gc.auto", "0")
        git(self.root, "config", "maintenance.auto", "false")

    def write(self, rel, data):
        p = self.root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(data, bytes):
            p.write_bytes(data)
        else:
            p.write_bytes(data.encode("utf-8"))
        return rel

    def commit(self, *rels, msg="c"):
        git(self.root, "add", "--", *rels)
        git(self.root, "commit", "-q", "--no-verify", "-m", msg)

    def close(self):
        def onerror(func, path, exc):
            if isinstance(exc[1], FileNotFoundError):       # gone already (a lock file git removed meanwhile)
                return
            try:
                os.chmod(path, stat.S_IWRITE)               # .git/objects files are read-only on Windows
                func(path)
            except FileNotFoundError:
                pass
        for attempt in range(3):
            shutil.rmtree(self.tmp.name, onerror=onerror)
            if not os.path.exists(self.tmp.name):
                return
            time.sleep(0.2 * (attempt + 1))                 # something was still writing: once more


def run_tool(script, *args, env=None):
    e = dict(os.environ)
    e.pop("FORBIDDEN_NAMES_FILE", None)
    e.pop("MODDY_FORBIDDEN_NAMES", None)
    e.update(env or {})
    return subprocess.run([sys.executable, str(TOOLS / script), *args], capture_output=True, text=True,
                          encoding="utf-8", errors="replace", env=e)


# ── secrets ──────────────────────────────────────────────────────────────────────────────────

class SecretScan(unittest.TestCase):

    def ids(self, text):
        return [rid for _l, rid, _d, _n in SP["find_shapes"](text)]

    def test_a_token_built_by_concatenation_is_caught(self):
        self.assertEqual(self.ids(f'print("{GH_TOKEN}")\n'), ["github-token"])
        self.assertIn("google-api-key", self.ids("k = " + "AI" + "za" + rnd(35, "g") + "\n"))

    def test_fakes_and_the_allow_marker_are_not_findings(self):
        self.assertEqual(self.ids("gh" + "p_" + "x" * 36), [])
        self.assertEqual(self.ids('API_KEY="your-api-key-goes-here-example"'), [])
        self.assertEqual(self.ids(f"{GH_TOKEN}  # secret-scan: allow a documented fake"), [])

    def test_base64_that_decodes_to_a_token_is_found(self):
        blob = base64.b64encode(("config: " + GH_TOKEN + " " + "padding " * 20).encode("utf-8")).decode("ascii")
        self.assertTrue(any(i.startswith("base64:") for i in self.ids(blob)))

    def test_a_live_value_is_found_and_never_printed(self):
        value = rnd(48, "live")
        guard = SP["LiveGuard"]({"FAKE_SERVICE_API_KEY": value})
        self.assertEqual(guard.variables(), ["FAKE_SERVICE_API_KEY"])
        self.assertEqual(guard.find("a\nleaked " + value[:40] + "\n"), [(2, "FAKE_SERVICE_API_KEY")])
        repo = Repo()
        try:
            repo.write("notes.txt", "the key is " + value + "\n")
            repo.commit("notes.txt")
            r = run_tool("secret-scan.py", "--repo", str(repo.root), "--tree", env={"FAKE_SERVICE_API_KEY": value})
            self.assertEqual(r.returncode, 1, r.stderr)
            self.assertIn("FAKE_SERVICE_API_KEY", r.stdout)
            self.assertNotIn(value[:20], r.stdout + r.stderr)
            r = run_tool("secret-scan.py", "--repo", str(repo.root), "--history", env={"FAKE_SERVICE_API_KEY": value})
            self.assertEqual(r.returncode, 1, r.stderr)
            self.assertNotIn(value[:20], r.stdout + r.stderr)
        finally:
            repo.close()

    def test_staged_scan_finds_what_the_index_adds(self):
        repo = Repo()
        try:
            repo.write("a.py", "x = 1\n")
            repo.commit("a.py")
            repo.write("a.py", "x = 1\ntok = '" + GH_TOKEN + "'\n")
            git(repo.root, "add", "a.py")
            r = run_tool("secret-scan.py", "--repo", str(repo.root), "--staged", "--no-live")
            self.assertEqual(r.returncode, 1)
            self.assertIn("a.py:2: [github-token]", r.stdout)
            self.assertNotIn(GH_TOKEN, r.stdout + r.stderr)
        finally:
            repo.close()


# ── leaks ────────────────────────────────────────────────────────────────────────────────────

class LeakScan(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def cats(self, text, name="a.py", forbidden=None):
        p = self.root / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")
        return [c for _r, _n, c, _w in LS["scan"]([name], forbidden, root=self.root)]

    def test_names_from_the_environment_refuse_a_message_and_are_never_echoed(self):
        name = "Zor" + "bax"
        msg = self.root / "MSG"
        msg.write_text("fix the door for " + name.lower() + "'s world\n# " + name + " in a comment is dropped\n",
                       encoding="utf-8")
        r = run_tool("leak-scan.py", "--message", str(msg), env={"MODDY_FORBIDDEN_NAMES": "Qwerty, " + name})
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("$MODDY_FORBIDDEN_NAMES #2", r.stdout)
        self.assertNotIn(name.lower(), (r.stdout + r.stderr).lower())
        msg.write_text(name + "es and " + name.lower() + "ia\n", encoding="utf-8")
        r = run_tool("leak-scan.py", "--message", str(msg), env={"MODDY_FORBIDDEN_NAMES": name})
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_a_routable_address_is_found(self):
        self.assertEqual(self.cats("server = '" + IP + "'\n"), ["ip"])
        self.assertEqual(self.cats("ping 10.0.0.7 and 127.0.0.1 and 192.168.1.20\n"), [])

    def test_neoforge_versions_are_not_addresses(self):
        quad = ".".join(["26", "3", "0", "117"])
        for line in ('"neoforge": "' + quad + '",',
                     "| 26.3 | " + quad + " |",
                     'vs = ["21.8.57", "' + quad + '"]',
                     "(\"" + quad + "\", \"26.3\")",
                     "x = '" + ".".join(["26", "3", "0", "61"]) + "-beta'",
                     "only Essential " + ".".join(["1", "4", "1", "1"]) + " (the newest is 1.5.2)"):
            self.assertEqual(self.cats(line + "\n"), [], line)
        # The exception is about the line, not the number: the same quad alone is still an address.
        self.assertEqual(self.cats("host = '" + quad + "'\n"), ["ip"])

    def test_an_email_is_found_and_a_placeholder_is_not(self):
        self.assertEqual(self.cats("mail " + EMAIL + "\n"), ["email"])
        self.assertEqual(self.cats("x@example.com noreply@anthropic.com\n"), [])

    def test_a_secret_shape_is_a_leak_too(self):
        self.assertEqual(self.cats("t = '" + GH_TOKEN + "'\n"), ["secret"])

    def test_a_committed_forbidden_list_is_refused_by_its_name(self):
        self.assertIn("private-work", self.cats("nothing\n", name="notes/forbidden-names.txt"))

    def test_the_forbidden_list_comes_from_outside_the_repository(self):
        lst = self.root / "outside" / "names.txt"
        lst.parent.mkdir()
        secret_name = "Zorbl" + "ington"
        lst.write_text("# private names\n" + secret_name + "\n", encoding="utf-8")
        f = LS["Forbidden"].load(lst)
        self.assertEqual(self.cats("hello " + secret_name.lower() + " there\n", forbidden=f), ["forbidden"])
        self.assertEqual(self.cats("hello " + secret_name + "s there\n", forbidden=f), [])   # word-bounded
        repo = Repo()
        try:
            repo.write("a.md", "made by " + secret_name + "\n")
            repo.commit("a.md")
            r = run_tool("leak-scan.py", "--dir", str(repo.root), env={"FORBIDDEN_NAMES_FILE": str(lst)})
            self.assertEqual(r.returncode, 1, r.stderr)
            self.assertNotIn(secret_name, r.stdout + r.stderr)               # masked: never echoes what matched
            r = run_tool("leak-scan.py", "--dir", str(repo.root))             # no list: built-in rules only
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            r = run_tool("leak-scan.py", "--dir", str(repo.root),
                         env={"FORBIDDEN_NAMES_FILE": str(self.root / "missing.txt")})
            self.assertEqual(r.returncode, 2)                                 # named and missing: refuse
        finally:
            repo.close()

    def test_staged_and_commit_modes(self):
        repo = Repo()
        try:
            repo.write("a.txt", "fine\n")
            repo.commit("a.txt")
            repo.write("a.txt", "fine\nhost " + IP + "\n")
            git(repo.root, "add", "a.txt")
            r = run_tool("leak-scan.py", "--repo", str(repo.root), "--staged")
            self.assertEqual(r.returncode, 1, r.stderr)
            self.assertIn("[ip]", r.stdout)
            git(repo.root, "commit", "-q", "--no-verify", "-m", "c2")
            repo.write("a.txt", "fine\n")
            repo.commit("a.txt", msg="take it out again")
            r = run_tool("leak-scan.py", "--repo", str(repo.root), "--commits", "--", "HEAD")
            self.assertEqual(r.returncode, 1)                                 # the history still carries it
        finally:
            repo.close()


# ── licences ─────────────────────────────────────────────────────────────────────────────────

class LicenceScan(unittest.TestCase):

    @classmethod
    def setUpClass(cls):
        cls.policy = LIC["Policy"](TOOLS / "licence-rules.json")

    def rules(self, text, path="x.py"):
        found, _first = LIC["judge"](self.policy, path, enumerate(text.splitlines(), 1))
        return [r for _p, _n, r, _w in found]

    def test_a_gpl_text_line_is_refused(self):
        self.assertIn("gnu-gpl", self.rules(GPL_LINE))
        self.assertEqual(self.rules(GPL_ID), ["spdx"])
        self.assertIn("licence-id", self.rules("bundled from a " + "LGPL" + "-3.0 project"))

    def test_allowed_headers_pass(self):
        self.assertEqual(self.rules("# SPDX-License-Identifier: MPL-2.0\n# SPDX-License-Identifier: MIT"), [])
        for f in ("tools/leak-scan.py", "tools/secret-scan.py", "tools/secret_patterns.py", "tools/bundle-check.py",
                  "tools/git-hooks/pre-commit", "tools/git-hooks/pre-push", "vendor/mmvu/player-install.py",
                  "bootstrap/install.sh", "CLAUDE.md", "README.md"):
            text = (ROOT / f).read_text(encoding="utf-8")
            self.assertEqual(self.rules(text, f), [], f)

    def test_a_line_that_only_names_a_licence_passes_with_a_reason(self):
        line = "Prism is " + "GPL" + "-3.0 and downloaded, never copied"
        self.assertEqual(self.rules(line + " <!-- licence-scan: allow names it -->"), [])
        self.assertEqual(self.rules(line + " # licence-scan: allow"), ["allow-needs-reason"])

    def test_the_register_reads_this_repositorys_table(self):
        text = (ROOT / "THIRD_PARTY.md").read_text(encoding="utf-8")
        rows = LIC["register_rows"](text)
        self.assertEqual(rows["vendor/mmvu/*"][1], "MIT")
        self.assertEqual(rows["bootstrap/install.ps1"][1], "MIT")
        self.assertEqual(rows["tools/leak-scan.py"][1], "MPL-2.0")
        self.assertTrue(LIC["covered"](rows, "vendor/mmvu/LICENSE"))

    def test_a_foreign_copyright_needs_a_row(self):
        repo = Repo()
        try:
            shutil.copy(TOOLS / "licence-rules.json", repo.root / "rules.json")
            repo.write("THIRD_PARTY.md", "| What | Source | Commit | Licence | Why |\n|---|---|---|---|---|\n"
                                         "| `lib/ok.py` | x | y | MIT (lib/LICENSE) | z |\n")
            notice = "# Copy" + "right (c) 2020 Someone Else\n"
            repo.write("lib/ok.py", notice)
            repo.write("lib/other.py", notice)
            repo.commit("THIRD_PARTY.md", "lib/ok.py", "lib/other.py")
            r = run_tool("licence-scan.py", "--repo", str(repo.root), "--rules", str(repo.root / "rules.json"), "--tree")
            self.assertEqual(r.returncode, 1, r.stderr)
            self.assertIn("lib/other.py:1: [copyright-unregistered]", r.stdout)
            self.assertNotIn("lib/ok.py", r.stdout)
            repo.write("lib/gpl.py", GPL_LINE + "\n")
            git(repo.root, "add", "lib/gpl.py")
            r = run_tool("licence-scan.py", "--repo", str(repo.root), "--rules", str(repo.root / "rules.json"),
                         "--staged")
            self.assertEqual(r.returncode, 1)
            self.assertIn("[gnu-gpl]", r.stdout)
        finally:
            repo.close()


# ── nothing bundled ──────────────────────────────────────────────────────────────────────────

def fake_jar():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
    return buf.getvalue()


class BundleCheck(unittest.TestCase):

    def test_judge(self):
        self.assertTrue(BC["judge"]("mods/essential.jar", None))
        self.assertTrue(BC["judge"]("x/readme.txt", fake_jar()))               # a renamed jar
        self.assertTrue(BC["judge"]("x/tool", b"\x7fELF\x02\x01\x01" + b"\0" * 20))
        self.assertIsNone(BC["judge"]("x/readme.txt", b"MZ is a postcode area\n"))
        self.assertIsNone(BC["judge"]("tools/install-hooks.sh", b"#!/usr/bin/env bash\n"))

    def test_a_committed_jar_is_refused(self):
        repo = Repo()
        try:
            repo.write("ok.py", "x = 1\n")
            repo.commit("ok.py")
            self.assertEqual(run_tool("bundle-check.py", "--repo", str(repo.root), "--tree").returncode, 0)
            repo.write("mods/voicechat.jar", fake_jar())
            git(repo.root, "add", "mods/voicechat.jar")
            r = run_tool("bundle-check.py", "--repo", str(repo.root), "--staged")
            self.assertEqual(r.returncode, 1, r.stderr)
            self.assertIn("mods/voicechat.jar", r.stdout)
            git(repo.root, "commit", "-q", "--no-verify", "-m", "add a jar")
            git(repo.root, "rm", "-q", "mods/voicechat.jar")
            git(repo.root, "commit", "-q", "--no-verify", "-m", "and remove it")
            self.assertEqual(run_tool("bundle-check.py", "--repo", str(repo.root), "--tree").returncode, 0)
            r = run_tool("bundle-check.py", "--repo", str(repo.root), "--history")
            self.assertEqual(r.returncode, 1)                                 # the history still carries it
            self.assertIn(":mods/voicechat.jar", r.stdout)
        finally:
            repo.close()


# ── this repository and its hooks ────────────────────────────────────────────────────────────

@unittest.skipIf(os.name == "nt" or not shutil.which("bash"), "the hooks run under git's own bash; tested on POSIX")
class Hooks(unittest.TestCase):

    def test_the_pre_commit_hook_refuses_a_token_and_a_jar(self):
        repo = Repo()
        try:
            for rel in ("secret-scan.py", "secret_patterns.py", "leak-scan.py", "licence-scan.py", "licence-rules.json",
                        "bundle-check.py", "install-hooks.sh", "git-hooks/pre-commit", "git-hooks/pre-push"):
                dst = repo.root / "tools" / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy(TOOLS / rel, dst)
            git(repo.root, "add", "tools")
            git(repo.root, "commit", "-q", "--no-verify", "-m", "tools")
            subprocess.run(["bash", str(repo.root / "tools" / "install-hooks.sh")], cwd=repo.root, check=True,
                           capture_output=True)
            repo.write("a.py", "t = '" + GH_TOKEN + "'\n")
            git(repo.root, "add", "a.py")
            r = git(repo.root, "commit", "-q", "-m", "a token", check=False)
            self.assertNotEqual(r.returncode, 0)
            self.assertIn(b"REFUSED", r.stderr)
            self.assertNotIn(GH_TOKEN.encode("ascii"), r.stdout + r.stderr)
            git(repo.root, "reset", "-q")
            repo.write("a.py", "x = 1\n")
            repo.write("lib/mod.jar", fake_jar())
            git(repo.root, "add", "a.py", "lib/mod.jar")
            r = git(repo.root, "commit", "-q", "-m", "a jar", check=False)
            self.assertNotEqual(r.returncode, 0)
            git(repo.root, "reset", "-q", "lib/mod.jar")
            r = git(repo.root, "commit", "-q", "-m", "clean", check=False)
            self.assertEqual(r.returncode, 0, r.stderr)
        finally:
            repo.close()


class ThisRepository(unittest.TestCase):

    def test_no_bundled_file_is_tracked(self):
        r = run_tool("bundle-check.py", "--tree")
        self.assertEqual(r.returncode, 0, r.stdout)


if __name__ == "__main__":
    unittest.main()
