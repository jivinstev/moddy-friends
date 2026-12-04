"""Tier 2's credentials: read, masked, never printed (tests/e2e/friends/README.md, "Tier 2").

`--session real --credentials DIR`: DIR holds one file per test account, `<role>.json` (roles: host, friend), written
and deleted by the maintainer's own launcher, mode 600, each

    {"name": "<Java name>", "uuid": "<32 hex>", "access_token": "<the game's access token>"}

This module only READS them. Nothing in this repository fetches, refreshes or stores a token. A token reaches the game
through a mode-600 argument file (`java @FILE`) that is deleted once the game has started, never through the command
line; every place the harness writes a command down (command.txt) has the token replaced by `***`.

Python 3.9, standard library only.
"""
import json, os, pathlib, re, stat, sys

ROLES = ("host", "friend")
NAME_RE = re.compile(r"[A-Za-z0-9_]{3,16}\Z")
HEX32 = re.compile(r"[0-9a-f]{32}\Z")
MASK = "***"


class BadCredentials(Exception):
    """A credentials file that cannot be used. The message never contains a token."""


class Account:
    """One test account. Its token is reachable only as .token(); repr and str never show it."""

    def __init__(self, role, name, uuid, token):
        self.role, self.name, self.uuid = role, name, uuid
        self._token = token

    def token(self):
        return self._token

    def __repr__(self):
        return f"Account({self.role!r}, {self.name!r}, {self.uuid!r}, token={MASK})"

    __str__ = __repr__


def _check_mode(p):
    """Refuse a file anyone but its owner can read (POSIX only: Windows has no such bits)."""
    if os.name == "nt":                                         # compat-ok: POSIX permission bits only
        return
    mode = stat.S_IMODE(p.stat().st_mode)
    if mode & 0o077:
        raise BadCredentials(f"{p.name}: mode {oct(mode)}; a credentials file must be mode 600 (chmod 600 {p.name})")


def read(directory, roles=ROLES, mask=None):
    """-> {role: Account}. Each token is handed to `mask` (default: GitHub Actions' ::add-mask:: when running there)
    before anything else is done with it."""
    d = pathlib.Path(directory)
    if not d.is_dir():
        raise BadCredentials(f"{d}: not a folder")
    mask = mask or github_mask
    out = {}
    for role in roles:
        p = d / f"{role}.json"
        if not p.is_file():
            raise BadCredentials(f"{p.name}: missing (one file per test account: {', '.join(r + '.json' for r in roles)})")
        _check_mode(p)
        try:
            doc = json.loads(p.read_text(encoding="utf-8"))
        except ValueError:
            raise BadCredentials(f"{p.name}: not JSON") from None
        tok = doc.get("access_token") if isinstance(doc, dict) else None
        if not isinstance(tok, str) or len(tok) < 8 or any(c.isspace() for c in tok):
            raise BadCredentials(f"{p.name}: no usable access_token")
        mask(tok)
        name, uid = doc.get("name"), str(doc.get("uuid", "")).replace("-", "").lower()
        if not isinstance(name, str) or not NAME_RE.match(name):
            raise BadCredentials(f"{p.name}: name is not a Java name")
        if not HEX32.match(uid):
            raise BadCredentials(f"{p.name}: uuid is not 32 hex")
        out[role] = Account(role, name, uid, tok)
    return out


def github_mask(token, stream=None):
    """On GitHub Actions, tell the runner to mask the token in every later log line (the runner hides this command
    line itself). Elsewhere nothing is printed."""
    if os.environ.get("GITHUB_ACTIONS") == "true":
        s = stream or sys.stdout
        s.write(f"::add-mask::{token}\n")
        s.flush()


def redact(argv, secrets):
    """A copy of argv with every secret replaced by ***, for writing a command down."""
    out = []
    for a in argv:
        for s in secrets:
            if s:
                a = a.replace(s, MASK)
        out.append(a)
    return out


def write_argfile(path, args):
    """Write `args` (the main class and the game's arguments, the token among them) to a mode-600 file for
    `java @path`. -> the path. The caller deletes it once the game has read it (delete_argfile)."""
    p = pathlib.Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    if p.exists():
        p.unlink()
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    fd = os.open(str(p), flags, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        for a in args:
            f.write('"' + a.replace("\\", "\\\\").replace('"', '\\"') + '"\n')
    return p


def delete_argfile(path):
    try:
        pathlib.Path(path).unlink()
    except FileNotFoundError:
        pass
