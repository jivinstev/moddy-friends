#!/usr/bin/env python3
"""bundle-check.py: no jar, zip, archive or executable binary is ever committed to this repository.

    python3 tools/bundle-check.py                    every tracked file (CI)
    python3 tools/bundle-check.py --staged           what the index adds or changes (the pre-commit hook)
    python3 tools/bundle-check.py --range REV...     what these commits add (git rev-list REV...; the pre-push hook)
    python3 tools/bundle-check.py --history          every commit reachable from any ref (CI)
    python3 tools/bundle-check.py PATH...            just these files

Exit 0 clean, 1 a finding, 2 the check could not run.

Essential, Simple Voice Chat, AutoModpack, Prism Launcher, NeoForge, Moddy and every other jar the installer puts in
place are DOWNLOADED at install time, pinned by version and hash, and never kept here (CLAUDE.md). A file is refused
by its NAME (.jar, .zip, .exe, .dll, .so, .dylib, .class, archives...) or by its first BYTES (a zip, a Windows PE,
an ELF or a Mach-O / Java class), so renaming a jar does not get it in. A test that needs a fake jar builds it at
test time in a temporary directory. There is no allow marker: a binary cannot carry one, and none is wanted.

Python 3.9+, standard library only.
"""
import argparse
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent

EXTENSIONS = {".jar", ".zip", ".war", ".ear", ".whl", ".egg", ".apk", ".class", ".exe", ".dll", ".msi", ".so",
              ".dylib", ".dmg", ".pkg", ".app", ".bin", ".7z", ".rar", ".tar", ".gz", ".tgz", ".xz", ".bz2", ".zst",
              ".mrpack"}
MAGIC = [
    (b"PK\x03\x04", "a zip archive (a jar is one)"),
    (b"PK\x05\x06", "an empty zip archive"),
    (b"PK\x07\x08", "a spanned zip archive"),
    (b"MZ", "a Windows executable"),
    (b"\x7fELF", "an ELF executable or library"),
    (b"\xca\xfe\xba\xbe", "a Mach-O universal binary or a Java class"),
    (b"\xfe\xed\xfa\xce", "a Mach-O binary"),
    (b"\xfe\xed\xfa\xcf", "a Mach-O binary"),
    (b"\xce\xfa\xed\xfe", "a Mach-O binary"),
    (b"\xcf\xfa\xed\xfe", "a Mach-O binary"),
    (b"7z\xbc\xaf\x27\x1c", "a 7-Zip archive"),
    (b"Rar!\x1a\x07", "a RAR archive"),
    (b"\x1f\x8b", "a gzip stream"),
    (b"\xfd7zXZ\x00", "an xz stream"),
    (b"BZh", "a bzip2 stream"),
]


def judge(path, head):
    """The reason PATH (whose first bytes are HEAD, or None when unknown) may not be committed, or None."""
    suffix = pathlib.PurePosixPath(path).suffix.lower()
    if suffix in EXTENSIONS:
        return f"a {suffix} file"
    if head:
        for magic, what in MAGIC:
            if magic == b"MZ" or magic == b"BZh":
                if head.startswith(magic) and b"\0" in head[:512]:     # a binary, not a text starting "MZ"/"BZh"
                    return what
            elif head.startswith(magic):
                return what
    return None


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True).stdout


def blob_head(repo, spec):
    try:
        return git(repo, "cat-file", "blob", spec)[:4096]
    except subprocess.CalledProcessError:
        return None


def check_tree(repo, paths=None):
    rels = paths or [p for p in git(repo, "ls-files", "-z").decode("utf-8", "replace").split("\0") if p]
    out = []
    for rel in sorted(rels):
        try:
            with open(pathlib.Path(repo) / rel, "rb") as fh:
                head = fh.read(4096)
        except OSError:
            head = None
        why = judge(rel, head)
        if why:
            out.append((rel, why))
    return out, len(rels)


def _diff_tree_entries(raw):
    """[(new blob sha, path)] from `git diff-tree -r -z` / `git diff --raw -z` output."""
    parts = raw.decode("utf-8", "replace").split("\0")
    out, i = [], 0
    while i < len(parts):
        meta = parts[i]
        if meta.startswith(":"):
            fields = meta[1:].split()
            out.append((fields[3], parts[i + 1]))
            i += 2
        else:
            i += 1
    return out


def check_staged(repo):
    raw = git(repo, "diff", "--cached", "--raw", "-z", "--no-renames", "--diff-filter=ACMRT")
    out = []
    entries = _diff_tree_entries(raw)
    for sha, path in entries:
        why = judge(path, blob_head(repo, sha))
        if why:
            out.append((path, why))
    return out, len(entries)


def check_commits(repo, revs):
    shas = git(repo, "rev-list", *revs).decode().split()
    out = []
    for sha in shas:
        raw = git(repo, "diff-tree", "-r", "-z", "--root", "--no-commit-id", "--no-renames", "--diff-filter=ACMRT", sha)
        for blob, path in _diff_tree_entries(raw):
            why = judge(path, blob_head(repo, blob))
            if why:
                out.append((f"{sha[:12]}:{path}", why))
    return out, len(shas)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("paths", nargs="*")
    how = ap.add_mutually_exclusive_group()
    how.add_argument("--tree", action="store_true")
    how.add_argument("--staged", action="store_true")
    how.add_argument("--range", action="store_true")
    how.add_argument("--history", action="store_true")
    ap.add_argument("--repo", default=str(ROOT))
    a = ap.parse_args(argv)
    repo = pathlib.Path(a.repo).resolve()
    try:
        if a.staged:
            found, n = check_staged(repo)
            unit = "staged file(s)"
        elif a.range or a.history:
            revs = ["--all"] if a.history else [r for r in a.paths if r != "--"]
            if not revs:
                print("bundle-check: --range needs rev-list arguments, e.g. -- TIP --not --remotes=origin",
                      file=sys.stderr)
                return 2
            found, n = check_commits(repo, revs)
            unit = "commit(s)"
        else:
            found, n = check_tree(repo, a.paths or None)
            unit = "file(s)"
    except subprocess.CalledProcessError as e:
        print(f"bundle-check: git failed: {e.stderr.decode('utf-8', 'replace').strip()}", file=sys.stderr)
        return 2
    for where, why in found:
        print(f"{where}: {why}: never committed here; the installer downloads it, pinned by version and hash")
    print(f"bundle-check: {n} {unit}, {len(found)} finding(s)", file=sys.stderr)
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
