#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
# This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL
# was not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/ (and tools/MPL-2.0.LICENSE.txt).
# Copyright (c) 2026 Moddy LLC. From Moddy the Wish Watch (github.com/jivinstev/ModdyTheWishWatch), tools/leak-scan.py
# at ed73fcdae778, adapted; THIRD_PARTY.md has its row.
"""leak-scan.py — fail when a file carries something private: an address, a key, a forbidden name.

    python3 tools/leak-scan.py                       # every tracked file (CI)
    python3 tools/leak-scan.py --staged              # what the index adds (the pre-commit hook)
    python3 tools/leak-scan.py --forbidden FILE      # add a forbidden list kept OUTSIDE this repository (else
                                                     # $FORBIDDEN_NAMES_FILE, else built-in rules only)
    python3 tools/leak-scan.py --show                # print what matched (default: masked)
    python3 tools/leak-scan.py PATH...               # scan just these files
    python3 tools/leak-scan.py --dir DIR             # every file under DIR (e.g. a tree a release is built from)
    python3 tools/leak-scan.py --message FILE        # a commit message (the commit-msg hook)
    python3 tools/leak-scan.py --commits REV...      # what these commits ADD: added lines, file names, messages and
                                                     # author/committer (git rev-list REV..., e.g. TIP --not --remotes);
                                                     # the pre-push hook (tools/git-hooks/)

Exit 0 clean, 1 findings, 2 a named forbidden list is missing or malformed.

TWO KINDS OF RULE, and the split between them is the design:

* BUILT-IN rules live here and are safe to publish, because they name SHAPES, never secrets: an email
  address, a routable IPv4 literal, a GCS bucket URL, a Telegram bot token, every credential shape in
  tools/secret_patterns.py (and the live secret values of the environment the scan runs in), and a committed
  forbidden list by its file name. CI runs these with no list at all.
* The FORBIDDEN LIST is private and is never committed, because the list itself would leak: names of
  private repositories, servers, hostnames and people this repository must never mention. It lives outside
  the repository, at the path $FORBIDDEN_NAMES_FILE or --forbidden names.

VERSION NUMBERS ARE NOT ADDRESSES. NeoForge for Minecraft 26.x has four-part versions (26.3.0.117) that are
also routable IPv4 literals. A dotted quad is not reported when its own line reads as a version line: the
quad carries a pre-release suffix (-beta), the line names NeoForge, neo, Minecraft, mc or version(s), or the
line also holds a two- or three-part version (1.21.8, 26.3). See _version_context.

A FINDING NEVER ECHOES WHAT IT MATCHED unless --show is given. Phrases are never printed even with
--show; a finding names the list entry by number instead.

FORBIDDEN LIST FORMAT, one entry per line (blank lines and `#` comments ignored):

    [category]               every entry below is reported under this name (default: forbidden)
    term                     a literal, matched case-insensitively at word boundaries
    re:REGEX                 a Python regex, case-insensitive
    phrases:PATH[:FIELD]     every FIELD (default `prompt`) of a JSONL file is a forbidden PHRASE, matched
                             after folding case and punctuation; only phrases of 4+ words are used, so a
                             common phrase cannot fire everywhere. PATH is relative to the list.
    path:GLOB                no file may live at a path matching GLOB (fnmatch, repo-relative)
    minwords:N               phrases loaded AFTER this line use N words as their minimum (default 4)
    allow:REGEX              a match whose text matches REGEX is not a finding (an allowlist, any category)
    skip:GLOB                files matching GLOB are not scanned
    except:GLOB              this SECTION's rules do not fire in files matching GLOB (every other section's still
                             do): a named, reviewable list of the files a section is not yet clean in
"""
import argparse
import fnmatch
import ipaddress
import json
import os
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MAX_BYTES = 2_000_000          # a larger file is data, scanned for paths only (and said so)
MIN_PHRASE_WORDS = 4


# ── which files are public ───────────────────────────────────────────────────────────────────

def tracked_files(root=ROOT):
    out = subprocess.run(["git", "ls-files", "-z"], cwd=root, capture_output=True, check=True).stdout
    return [p for p in out.decode("utf-8", "replace").split("\0") if p]


def public_files(root=ROOT):
    """Every tracked file: this whole repository is public."""
    return tracked_files(root)


DIR_SKIP = {".git", "build", "run", ".gradle", "logs"}


def dir_files(d):
    """Every file under D, repo-relative, except git and build state."""
    d = pathlib.Path(d)
    out = []
    for dirpath, dirnames, filenames in os.walk(d):
        if pathlib.Path(dirpath) == d:
            dirnames[:] = [x for x in dirnames if x not in DIR_SKIP]
        for f in filenames:
            out.append(os.path.relpath(os.path.join(dirpath, f), d).replace(os.sep, "/"))
    return sorted(out)


# ── rules ────────────────────────────────────────────────────────────────────────────────────

class Rule:
    def __init__(self, category, kind, pattern, label, check=None):
        self.category, self.kind, self.pattern, self.label, self.check = category, kind, pattern, label, check


_VERSION_WORD = re.compile(r"(?<![A-Za-z])(?:neoforge|neo|minecraft|mc|versions?)(?![A-Za-z])", re.I)
_OTHER_VERSION = re.compile(r"(?<![\d.])\d{1,3}\.\d{1,3}(?:\.\d{1,3})?(?![\d.]*\d)")


def _version_context(m):
    """True when the dotted quad M is a version number, not an address: it carries a pre-release suffix
    (26.3.0.61-beta), or its line names NeoForge / neo / Minecraft / mc / version(s), or its line also holds a two- or
    three-part version (1.21.8, 26.3). NeoForge for Minecraft 26.x is versioned 26.<minor>.<patch>.<build>."""
    line = m.string
    if re.match(r"-(?:alpha|beta|rc|pre|snapshot)", line[m.end():], re.I):
        return True
    return bool(_VERSION_WORD.search(line) or _OTHER_VERSION.search(line))


def _routable_ipv4(m):
    """A real address someone could reach: not loopback, private, link-local, documentation or a
    version number that happens to have four parts (those are skipped by the lookarounds)."""
    if _version_context(m):
        return False
    try:
        ip = ipaddress.IPv4Address(m.group(0))
    except ValueError:
        return False
    doc = any(ip in ipaddress.ip_network(n) for n in ("192.0.2.0/24", "198.51.100.0/24", "203.0.113.0/24",
                                                      "100.64.0.0/10"))   # + carrier-grade NAT
    if str(ip) in ("1.2.3.4", "4.3.2.1", "8.8.8.8", "1.1.1.1"):          # the placeholders everyone types
        return False
    return not (ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_multicast
                or ip.is_unspecified or ip.is_reserved or doc or str(ip).startswith("0."))


#: Placeholders that are not addresses or buckets anyone owns.
_SAFE_EMAIL = re.compile(r"(@example\.(com|org|net)$|\.example$|\.invalid$|\.test$|^noreply@anthropic\.com$|@users\.noreply\.github\.com$"
                         r"|^git@github\.com$|^noreply@|^you@|^user@|^name@|^someone@)", re.I)
_SAFE_BUCKET = re.compile(r"^gs://(bucket|b|c|x|example[a-z0-9._-]*|my-[a-z0-9._-]+|your-[a-z0-9._-]+)/?$", re.I)

BUILTIN = [
    Rule("email", "re", re.compile(r"(?<![\w.+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}\b"),
         "an email address", check=lambda m: not _SAFE_EMAIL.search(m.group(0))),
    Rule("ip", "re", re.compile(r"(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?![\d.]*\d)"),
         "a routable IPv4 address", check=_routable_ipv4),
    Rule("bucket", "re", re.compile(r"gs://[a-z0-9][a-z0-9._-]*"),
         "a GCS bucket URL", check=lambda m: not _SAFE_BUCKET.match(m.group(0))),
    Rule("telegram", "re", re.compile(r"\b\d{8,10}:[A-Za-z0-9_-]{35}\b|api\.telegram\.org/bot\d|\bt\.me/[A-Za-z0-9_]{4,}"),
         "a Telegram bot token or link"),
]


def _secret_lib():
    """tools/secret_patterns.py, the one library of what a credential looks like (shared with tools/secret-scan.py).
    Exec'd, never imported (stale bytecode). Its findings carry no matched text, so nothing here can echo a key."""
    src = pathlib.Path(__file__).resolve().parent / "secret_patterns.py"
    ns = {"__name__": "_secret_patterns", "__file__": str(src)}
    exec(compile(src.read_text(encoding="utf-8"), str(src), "exec"), ns)
    return ns


SECRETS = _secret_lib()
_LIVE = None


def live_guard():
    """The live secret values of this environment, loaded once (in memory only; see secret_patterns.LiveGuard)."""
    global _LIVE
    if _LIVE is None:
        _LIVE = SECRETS["LiveGuard"]()
    return _LIVE

#: Files that must never be committed, by name. Safe to publish: a name says nothing.
BUILTIN_PATHS = [
    ("private-work", "*forbidden-names*", "a forbidden-names list (it lives outside the repository)"),
    ("private-work", "*leak-forbidden*", "a forbidden list (it lives outside the repository)"),
    ("private-work", ".env.local", "machine-local settings"),
]


def _norm(text):
    return " " + re.sub(r"\s+", " ", re.sub(r"[^a-z0-9]+", " ", text.lower())).strip() + " "


class Forbidden:
    def __init__(self):
        self.rules, self.phrases, self.paths, self.allow, self.skip = [], [], [], [], []
        self.excepts = {}                              # category -> [glob]: that section's rules skip these files

    @classmethod
    def load(cls, path):
        f = cls()
        path = pathlib.Path(path)
        category = "forbidden"
        minwords = MIN_PHRASE_WORDS
        for n, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            label = f"{path.name}:{n}"
            m = re.fullmatch(r"\[([a-z0-9_-]+)\]", line)
            if m:
                category = m.group(1)
            elif line.startswith("re:"):
                try:
                    f.rules.append(Rule(category, "re", re.compile(line[3:], re.I), label))
                except re.error as e:
                    raise ValueError(f"{label}: bad regex: {e}")
            elif line.startswith("minwords:"):
                try:
                    minwords = int(line[len("minwords:"):])
                except ValueError:
                    raise ValueError(f"{label}: minwords wants a number")
            elif line.startswith("phrases:"):
                spec = line[len("phrases:"):]
                src, _, field = spec.partition(":")
                src_path = (path.parent / src).resolve()
                if not src_path.exists():
                    raise ValueError(f"{label}: no such file for phrases: {src}")
                for k, row in enumerate(src_path.read_text(encoding="utf-8").splitlines(), 1):
                    if not row.strip():
                        continue
                    try:
                        val = json.loads(row).get(field or "prompt")
                    except (ValueError, AttributeError):
                        continue
                    if isinstance(val, str) and len(_norm(val).split()) >= minwords:
                        f.phrases.append((category, _norm(val), f"{label} ({src_path.name} row {k})"))
            elif line.startswith("path:"):
                f.paths.append((category, line[5:], label))
            elif line.startswith("allow:"):
                f.allow.append(re.compile(line[6:], re.I))
            elif line.startswith("skip:"):
                f.skip.append(line[5:])
            elif line.startswith("except:"):
                f.excepts.setdefault(category, []).append(line[len("except:"):])
            else:
                f.rules.append(Rule(category, "re", re.compile(r"(?<![A-Za-z0-9])" + re.escape(line)
                                                               + r"(?![A-Za-z0-9])", re.I), label))
        return f


def find_forbidden_list(explicit):
    """--forbidden, else $FORBIDDEN_NAMES_FILE; None = built-in rules only.
    A list that is NAMED and missing is an error, never a quiet fall-back to fewer rules."""
    for candidate in (explicit, os.environ.get("FORBIDDEN_NAMES_FILE")):
        if not candidate:
            continue
        if pathlib.Path(candidate).expanduser().exists():
            return pathlib.Path(candidate).expanduser()
        raise FileNotFoundError(candidate)
    return None


#: Names kept out of every public repository, the list itself included: they live in the environment (our cloud
#: environment's variables, or your shell), never in a file a commit could carry. Comma- or newline-separated, each
#: matched as a whole word in any case. A finding names the entry by number, never the name.
NAMES_VAR = "FORBIDDEN_NAMES"


def env_names(forbidden):
    """Add $FORBIDDEN_NAMES to FORBIDDEN as whole-word rules; returns how many."""
    names = [n.strip() for n in re.split(r"[,\n]", os.environ.get(NAMES_VAR, "")) if n.strip()]
    for k, name in enumerate(names, 1):
        forbidden.rules.append(Rule("name", "re", re.compile(r"(?<![A-Za-z0-9])" + r"\s+".join(re.escape(w) for w in name.split())
                                                             + r"(?![A-Za-z0-9])", re.I), f"${NAMES_VAR} #{k}"))
    return len(names)


# ── the scan ─────────────────────────────────────────────────────────────────────────────────

def mask(text):
    text = text.strip()
    return text[:1] + "…" + f"({len(text)} chars)" if len(text) > 1 else "…"


#: Licence and notice files credit upstream authors by address; that is attribution, not a leak.
#: A third-party licence or notice names its authors: an email there is attribution. third_party/ holds only those.
#: Upstream text kept verbatim (a bundled component's licence and notices): its authors' names are their credits, so
#: the $FORBIDDEN_NAMES rules skip it. Our own THIRD_PARTY.md rows are still scanned.
_UPSTREAM_TEXT = re.compile(r"(^|/)third_party/")
_ATTRIBUTION = re.compile(r"(^|/)(NOTICE|THIRD_PARTY|LICEN[CS]E|AUTHORS|CREDITS)[^/]*$|\.NOTICE\.txt$|(^|/)third_party/", re.I)


def scan(paths, forbidden=None, root=ROOT, show=False):
    """[(path, line, category, what)] for every finding. `what` is masked unless show."""
    forbidden = forbidden or Forbidden()
    rules = BUILTIN + forbidden.rules
    path_rules = BUILTIN_PATHS + forbidden.paths
    findings = []
    for rel in paths:
        if any(fnmatch.fnmatch(rel, g) for g in forbidden.skip):
            continue
        for category, glob, label in path_rules:
            if fnmatch.fnmatch(rel, glob) or fnmatch.fnmatch(rel.rsplit("/", 1)[-1], glob):
                findings.append((rel, 0, category, f"a forbidden path ({label})"))
        p = pathlib.Path(root) / rel
        try:
            if not p.is_file() or p.stat().st_size > MAX_BYTES:
                continue
            data = p.read_bytes()
        except OSError:
            continue
        if b"\0" in data[:8192]:
            continue                                   # binary
        text = data.decode("utf-8", "replace")
        excepted = {c for c, globs in forbidden.excepts.items() if any(fnmatch.fnmatch(rel, g) for g in globs)}
        for n, line in enumerate(text.splitlines(), 1):
            for r in rules:
                if r.category in excepted:
                    continue
                if r.category == "email" and r in BUILTIN and _ATTRIBUTION.search(rel):
                    continue
                if r.category == "name" and _UPSTREAM_TEXT.search(rel):
                    continue
                for m in r.pattern.finditer(line):
                    if r.check and not r.check(m):
                        continue
                    if any(a.search(m.group(0)) for a in forbidden.allow):
                        continue
                    what = m.group(0) if show else mask(m.group(0))
                    findings.append((rel, n, r.category, f"{r.label}: {what}"))
        for n, rid, desc, length in SECRETS["find_shapes"](text):      # the shared secret shapes (secret_patterns)
            findings.append((rel, n, "secret", f"{desc} [{rid}] ({length} chars)"))
        for n, var in live_guard().find(text):                         # and this environment's real values
            findings.append((rel, n, "secret", f"the live value of ${var}"))
        if forbidden.phrases:
            folded = _norm(text)
            for category, phrase, label in forbidden.phrases:
                if phrase in folded:
                    findings.append((rel, 0, category, f"a forbidden phrase, list entry {label}"))
    return findings


EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"


def _git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, check=True).stdout


def commit_added(repo, sha):
    """{path: added text} for one commit against its first parent (the empty tree for a root commit), plus its
    message and author/committer under the pseudo-path COMMIT_MESSAGE. A deleted file adds nothing; a binary file is
    named (its path is scanned) with no text."""
    parents = _git(repo, "rev-list", "--parents", "-n1", sha).decode().split()
    base = parents[1] if len(parents) > 1 else EMPTY_TREE
    added, cur = {}, None
    diff = _git(repo, "diff", "--no-color", "--no-renames", "--no-ext-diff", "-U0", "--diff-filter=ACMRT", base, sha)
    for line in diff.decode("utf-8", "replace").splitlines():
        if line.startswith("+++ "):
            cur = line[6:] if line.startswith("+++ b/") else None
            if cur is not None:
                added.setdefault(cur, [])
        elif line.startswith("Binary files ") and " and b/" in line:
            added.setdefault(line.rsplit(" and b/", 1)[1].rsplit(" differ", 1)[0], [])
        elif cur is not None and line.startswith("+"):
            added[cur].append(line[1:])
    meta = _git(repo, "show", "-s", "--format=%an <%ae>%n%cn <%ce>%n%B", sha).decode("utf-8", "replace")
    out = {p: "\n".join(v) + ("\n" if v else "") for p, v in added.items()}
    out["COMMIT_MESSAGE"] = meta
    return out


def _added_from_diff(diff):
    added, cur = {}, None
    for line in diff.decode("utf-8", "replace").splitlines():
        if line.startswith("+++ "):
            cur = line[6:] if line.startswith("+++ b/") else None
            if cur is not None:
                added.setdefault(cur, [])
        elif line.startswith("Binary files ") and " and b/" in line:
            added.setdefault(line.rsplit(" and b/", 1)[1].rsplit(" differ", 1)[0], [])
        elif cur is not None and line.startswith("+"):
            added[cur].append(line[1:])
    return {p: "\n".join(v) + ("\n" if v else "") for p, v in added.items()}


def _scan_texts(files, forbidden, show, prefix=""):
    import tempfile
    with tempfile.TemporaryDirectory() as tmp:
        work = pathlib.Path(tmp)
        for rel, text in files.items():
            dst = work / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_text(text, encoding="utf-8")
        return [(prefix + rel, n, cat, what) for rel, n, cat, what in scan(sorted(files), forbidden, root=work, show=show)]


def scan_staged(forbidden=None, repo=ROOT, show=False):
    """Findings for what the index ADDS (added lines and new file names), for the pre-commit hook."""
    diff = _git(repo, "diff", "--cached", "--no-color", "--no-renames", "--no-ext-diff", "--no-textconv", "-U0",
                "--diff-filter=ACMRT")
    files = _added_from_diff(diff)
    return files, _scan_texts(files, forbidden, show)


def scan_commits(revs, forbidden=None, repo=ROOT, show=False):
    """Findings for what the commits `git rev-list REVS` ADD, each path prefixed with its short sha. Every commit is
    scanned on its own, so a leak added and then deleted again is still found: the history would carry it."""
    import tempfile
    shas = _git(repo, "rev-list", "--reverse", *revs).decode().split()
    findings = []
    with tempfile.TemporaryDirectory() as tmp:
        for sha in shas:
            work = pathlib.Path(tmp) / sha
            files = commit_added(repo, sha)
            for rel, text in files.items():
                dst = work / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                dst.write_text(text, encoding="utf-8")
            for rel, n, cat, what in scan(sorted(files), forbidden, root=work, show=show):
                findings.append((f"{sha[:12]}:{rel}", n, cat, what))
    return shas, findings


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0],
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="*", help="scan just these (repo-relative) files")
    ap.add_argument("--tree", action="store_true", help="every tracked file (the default)")
    ap.add_argument("--staged", action="store_true", help="what the index adds (the pre-commit hook)")
    ap.add_argument("--forbidden", help="the private forbidden list (see the format above)")
    ap.add_argument("--show", action="store_true", help="print what matched (never a phrase)")
    ap.add_argument("--summary", action="store_true", help="counts by category and file only")
    ap.add_argument("--message", metavar="FILE",
                    help="a commit message file (the commit-msg hook): scanned as COMMIT_MESSAGE")
    ap.add_argument("--dir", help="scan every file under this directory (a materialised public tree)")
    ap.add_argument("--commits", action="store_true",
                    help="the positional arguments are `git rev-list` arguments: scan what those commits add")
    ap.add_argument("--repo", default=str(ROOT), help="the repository --commits reads (default: this one)")
    args = ap.parse_args(argv)

    try:
        listed = find_forbidden_list(args.forbidden)
        forbidden = Forbidden.load(listed) if listed else Forbidden()
        named = env_names(forbidden)
    except FileNotFoundError as e:
        print(f"leak-scan: the forbidden list {e} does not exist (named by --forbidden or "
              f"$FORBIDDEN_NAMES_FILE); refusing to scan with fewer rules than asked for", file=sys.stderr)
        return 2
    except ValueError as e:
        print(f"leak-scan: {e}", file=sys.stderr)
        return 2

    if args.message:
        text = pathlib.Path(args.message).read_text(encoding="utf-8", errors="replace")
        text = text.split("\n# ------------------------ >8 ------------------------", 1)[0]   # commit -v's diff
        text = "\n".join(l for l in text.splitlines() if not l.startswith("#")) + "\n"
        files = {"COMMIT_MESSAGE": text}
        findings = _scan_texts(files, forbidden, args.show)
    elif args.staged:
        try:
            files, findings = scan_staged(forbidden, repo=args.repo, show=args.show)
        except subprocess.CalledProcessError as e:
            print(f"leak-scan: git failed: {e.stderr.decode(errors='replace').strip()}", file=sys.stderr)
            return 2
    elif args.commits:
        if not args.paths:
            print("leak-scan: --commits needs rev-list arguments, e.g. -- TIP --not --remotes", file=sys.stderr)
            return 2
        try:
            files, findings = scan_commits(args.paths, forbidden, repo=args.repo, show=args.show)
        except subprocess.CalledProcessError as e:
            print(f"leak-scan: git failed: {e.stderr.decode(errors='replace').strip()}", file=sys.stderr)
            return 2
    else:
        root = ROOT
        if args.dir:
            root = pathlib.Path(args.dir).resolve()
            files = dir_files(root)
        elif args.paths:
            files = args.paths
        elif args.tree:
            files = tracked_files()
        else:
            files = public_files(root)
        findings = scan(files, forbidden, root=root, show=args.show)
    where = ("built-in rules only" if not listed else
             f"built-in rules + {len(forbidden.rules)} terms, {len(forbidden.phrases)} phrases, "
             f"{len(forbidden.paths)} paths from the forbidden list")
    if named:
        where += f", {named} name(s) from ${NAMES_VAR}"
    if args.summary:
        by = {}
        for rel, _n, cat, _w in findings:
            by.setdefault(cat, {}).setdefault(rel, 0)
            by[cat][rel] += 1
        for cat in sorted(by):
            print(f"{cat}: {sum(by[cat].values())} in {len(by[cat])} file(s)")
            for rel, k in sorted(by[cat].items(), key=lambda kv: -kv[1])[:15]:
                print(f"    {k:5d}  {rel}")
    else:
        for rel, n, cat, what in findings:
            print(f"{rel}:{n}: [{cat}] {what}")
    unit = "commit(s)" if args.commits else "file(s)"
    print(f"leak-scan: {len(files)} {unit}, {len(findings)} finding(s) ({where})",
          file=sys.stderr)
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
