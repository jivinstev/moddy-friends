"""The friends list: who may join the games this computer user hosts (F15, docs/FRIENDS_MOD_PLAN.md "The friends list").

One file per computer user, shared by this installer and the Moddy Friends mod (every Minecraft version and instance
reads the same list):

    Windows  %APPDATA%\\moddy-friends\\friends.json
    macOS    ~/Library/Application Support/moddy-friends/friends.json
    Linux    $XDG_DATA_HOME/moddy-friends/friends.json   (default ~/.local/share/moddy-friends/friends.json)

    {"schema": 1,
     "friends": [{"uuid": "<32 lowercase hex>", "name": "<Java name>", "added": "YYYY-MM-DDTHH:MM:SSZ"}]}

`uuid` is who the friend is; `name` is for display (refreshed from Mojang: names can change). At most 200 friends, no
uuid twice. Keys this installer does not know (in the file or in an entry) are kept as they are.

A change is made to the file as it is on disk at that moment (re-read, then changed by uuid), and written atomically (a
temporary file in the same folder, then a rename), so the installer and a running game never lose each other's change.
A file that does not parse, whose `schema` is not 1, or that breaks a rule above is never overwritten: this refuses,
and says so. A missing file is an empty list. The bytes are `json.dumps(indent=2, sort_keys=True)` and a newline, the
same in the Java installer (FriendList.java).
"""
import datetime, json, os, pathlib, re, sys, tempfile

from . import invite as V

SCHEMA = 1
MAX = 200
FOLDER = "moddy-friends"
FILE = "friends.json"
ADDED_RE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")


class BadFriends(Exception):
    """The friends file cannot be read or written; the file is left as it is."""


def default_path(env=None, platform=None, home=None):
    """This computer user's friends file."""
    env = os.environ if env is None else env
    platform = sys.platform if platform is None else platform
    home = pathlib.Path(home) if home is not None else pathlib.Path.home()
    if platform.startswith("win"):
        base = pathlib.Path(env["APPDATA"]) if env.get("APPDATA") else home / "AppData" / "Roaming"
    elif platform == "darwin":
        base = home / "Library" / "Application Support"
    else:
        x = env.get("XDG_DATA_HOME") or ""
        base = pathlib.Path(x) if x and pathlib.PurePosixPath(x).is_absolute() else home / ".local" / "share"
    return base / FOLDER / FILE


def empty():
    return {"schema": SCHEMA, "friends": []}


def clip(o):
    s = json.dumps(o, sort_keys=True, ensure_ascii=True)
    return s if len(s) <= 120 else s[:120]


def check(doc, where):
    """Raises BadFriends when `doc` is not a friends list this installer may rewrite. -> doc."""
    if not isinstance(doc, dict):
        raise BadFriends(f"{where} is not a friends list (not a JSON object): it was left as it is")
    if doc.get("schema") != SCHEMA or isinstance(doc.get("schema"), bool):
        raise BadFriends(f"{where} is schema {json.dumps(doc.get('schema'))}; this installer reads {SCHEMA} (a newer "
                         "Moddy Friends wrote it?): it was left as it is")
    fl = doc.get("friends")
    if not isinstance(fl, list):
        raise BadFriends(f"{where}: `friends` is not a list: the file was left as it is")
    if len(fl) > MAX:
        raise BadFriends(f"{where} lists {len(fl)} friends, more than {MAX}: the file was left as it is")
    seen = set()
    for e in fl:
        ok = (isinstance(e, dict) and isinstance(e.get("uuid"), str) and V.UUID_RE.fullmatch(e["uuid"])
              and isinstance(e.get("name"), str) and V.NAME_RE.fullmatch(e["name"])
              and isinstance(e.get("added"), str) and ADDED_RE.fullmatch(e["added"]))
        if not ok:
            raise BadFriends(f"{where}: a friend entry is not one Moddy Friends writes ({clip(e)}): the file was left "
                             "as it is")
        if e["uuid"] in seen:
            raise BadFriends(f"{where} lists the account {e['uuid']} twice: the file was left as it is")
        seen.add(e["uuid"])
    return doc


def read(path):
    """The list in `path` (an empty one when there is no file), checked. Raises BadFriends."""
    p = pathlib.Path(path)
    if not p.exists():
        return empty()
    try:
        text = p.read_text(encoding="utf-8")
        doc = json.loads(text)
    except (OSError, ValueError) as e:
        why = "could not be read" if isinstance(e, OSError) else "is not readable JSON"
        raise BadFriends(f"{p} {why}, so it was left as it is: fix or move it, then try again")
    return check(doc, p)


def dumps(doc):
    return json.dumps(doc, indent=2, sort_keys=True, ensure_ascii=True) + "\n"


def write(path, doc):
    """`doc`, checked, into `path` atomically."""
    p = pathlib.Path(path)
    data = dumps(check(doc, p)).encode("utf-8")
    tmp = None
    try:
        p.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp = tempfile.mkstemp(prefix=".friends-", suffix=".tmp", dir=str(p.parent))
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        os.replace(tmp, str(p))
    except BaseException as e:
        if tmp:
            try:
                os.unlink(tmp)
            except OSError:
                pass
        if isinstance(e, OSError):
            raise BadFriends(f"{p} could not be written ({e.strerror or e}): it was left as it is")
        raise


def now_utc():
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def ordered(doc):
    """The friends as the list shows them: by name (case ignored), then by uuid."""
    return sorted(doc["friends"], key=lambda e: (e["name"].lower(), e["uuid"]))


def add(path, uuid, name, added=None):
    """Adds the account `uuid` (checked with Mojang by the caller) as `name`. -> ("added", None),
    ("already", None) or ("renamed", the old name): a friend already on the list keeps their `added`, and their name is
    refreshed."""
    if not (V.UUID_RE.fullmatch(uuid or "") and V.NAME_RE.fullmatch(name or "")):
        raise BadFriends(f"not a Java account: {name!r} {uuid!r}")
    doc = read(path)
    for e in doc["friends"]:
        if e["uuid"] == uuid:
            if e["name"] == name:
                return "already", None
            old, e["name"] = e["name"], name
            write(path, doc)
            return "renamed", old
    if len(doc["friends"]) >= MAX:
        raise BadFriends(f"your friends list is full ({MAX} friends): remove one first")
    doc["friends"].append({"uuid": uuid, "name": name, "added": added or now_utc()})
    write(path, doc)
    return "added", None


def find(doc, key):
    """The entry `key` names: an account id (32 hex digits, dashes and case ignored), else a name (case ignored)."""
    k = (key or "").strip()
    u = k.lower().replace("-", "")
    for e in doc["friends"]:
        if (V.UUID_RE.fullmatch(u) and e["uuid"] == u) or e["name"].lower() == k.lower():
            return e
    return None


def remove(path, key):
    """Removes the friend `key` names (see find). -> the removed entry, or None when no friend matches (nothing is
    written then)."""
    doc = read(path)
    e = find(doc, key)
    if e is None:
        return None
    doc["friends"] = [x for x in doc["friends"] if x["uuid"] != e["uuid"]]
    write(path, doc)
    return e


def refresh(path, names):
    """Renames friends whose Java name changed: `names` is {uuid: the name Mojang gives now}. Writes only when a name
    changed. -> [(old, new)]."""
    doc = read(path)
    changed = []
    for e in doc["friends"]:
        n = names.get(e["uuid"])
        if n and n != e["name"] and V.NAME_RE.fullmatch(n):
            changed.append((e["name"], n))
            e["name"] = n
    if changed:
        write(path, doc)
    return changed
