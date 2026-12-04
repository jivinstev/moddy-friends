"""The settings the host's install writes into its instance (F14, F17), besides the jars:

* `config/e4all/e4all.toml`: `offlineMode = false` (Online Mode on: every player must own a real Minecraft account)
  and `welcomeShown = true` (no first-hosting message with a Discord link in a child's chat). Only those two keys are
  ours: in a file that is already there (e4all writes it on its first start) every other line stays as it is, and a
  key is rewritten only when it says something else. A missing file is written with just the two keys; e4all adds
  its other settings, with its own defaults, when it starts.
* `automodpack/server.conf`: what AutoModpack sends to friends. Written only when the instance has none: AutoModpack's
  own factory values for its `main` group (every jar in `mods/`, `kubejs/**` and `emotes/*`; its usual exclusions;
  `options.txt` and `config/**` editable by the friend), with one change: `auto-exclude-server-side-mods: DISABLED`, so
  every jar in the host's `mods/` reaches the friends, except Moddy Friends itself (`exclude`: `mods/moddyfriends*.jar`):
  every friend's game already has the identical jar from this installer, and a jar the pack carries that neither
  Modrinth nor CurseForge knows makes AutoModpack show each friend a red "not found" warning. The host's game is a
  client, so every jar there already runs on one, and AutoModpack's best-effort drop of dedicated-server jars could
  otherwise leave out e4all or Simple Voice Chat, which a friend must keep. (AutoModpack never packs its own jar: each
  friend's copy follows the host's version.) A file that is already there is the host's: only that exclusion is added,
  to each one-line `exclude: [...]` list it has (`amp_exclude`), and every other byte stays. Every other setting is
  AutoModpack's own default, which it fills in when it starts; the per-session address (`advertised-endpoint-*`) is
  set by the Moddy Friends mod, never here (the mod also keeps the exclusion, each time it starts).

* `automodpack/client.conf` (host and friend): `pinned-mod-ids: [moddyfriends]`, so AutoModpack's first install of a
  host's pack keeps Moddy Friends in `mods/`. AutoModpack moves out of `mods/` every jar its pack does not carry unless
  that jar's mod id is pinned, and the pack leaves Moddy Friends out (above). AutoModpack reads this file once, early
  at start, before any other mod runs, so it is written here, before the first launch (the mod keeps it too, from the
  next start). A missing file is written with just that key (AutoModpack fills in the rest with its defaults); in a
  file that is there the id is added to its one-line `pinned-mod-ids` list (`amp_pin`), and every other byte stays.

The state file records each one under `config`: {"path", "kind": "keys" | "file" | "pin", "created": bool, "sha256"} --
`created` when this installer made the file, and `sha256` the bytes it wrote. Repair puts back our two e4all keys, the
exclusion of Moddy Friends from the pack, its pin in client.conf, and a missing file this installer had made; uninstall deletes only a file this
installer made and nothing has changed since.
"""
import hashlib, os, pathlib, re

E4ALL = "config/e4all/e4all.toml"
E4ALL_KEYS = (("offlineMode", "false"), ("welcomeShown", "true"))
E4ALL_NEW = ("# Moddy: Play with Friends keeps these two: Online Mode on (only real Minecraft accounts can join) and no\n"
             "# welcome message. e4all adds its other settings when it starts.\n"
             "offlineMode = false\n"
             "welcomeShown = true\n")
AMP = "automodpack/server.conf"
AMP_NEW = """# Written by Moddy: Play with Friends: AutoModpack's own factory pack, with two changes. Every jar in this game's mods
# folder goes to your friends (auto-exclude-server-side-mods: DISABLED): this game is a client, so each of them runs on
# one, and e4all and Simple Voice Chat must reach them. Moddy Friends stays out (exclude): every friend has it already.
# AutoModpack fills in every other setting with its defaults when it starts.
modpack {
  name: ""
  General {
    main {
      description: "Core modpack files"
      selection: REQUIRED
      auto-exclude-server-side-mods: DISABLED
      from-server: ["mods/*.jar", "kubejs/**", "emotes/*"]
      exclude: ["**/.*", "**/.*/**", "**/*.{tmp,disabled,bak}", "kubejs/server_scripts/**", "mods/moddyfriends*.jar"]
      editable: ["options.txt", "config/**"]
    }
  }
}
"""
OWN_JAR = "mods/moddyfriends*.jar"          # the Moddy Friends mod: every friend has it, so never in the pack
AMP_CLIENT = "automodpack/client.conf"
OWN_ID = "moddyfriends"                    # its mod id: pinned, so AutoModpack's first install keeps the jar
AMP_CLIENT_NEW = "pinned-mod-ids: [moddyfriends]\n"
PATHS = (E4ALL, AMP, AMP_CLIENT)
KINDS = {E4ALL: "keys", AMP: "file", AMP_CLIENT: "pin"}


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def write_atomic(p, data):
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_name(p.name + ".part")
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, p)


def set_keys(text, keys):
    """`text` (a TOML file) with each top-level `key = value` of `keys` saying our value: a line that says something
    else is replaced (keeping its line ending), a missing key is added at the top; every other line is kept byte for
    byte. -> the new text (the same string when nothing needed changing)."""
    nl = "\r\n" if "\r\n" in text else "\n"
    lines = text.split("\n")
    found = set()
    for i, line in enumerate(lines):
        bare = line[:-1] if line.endswith("\r") else line
        if bare.strip().startswith("["):
            break                                   # past the top-level keys
        for k, v in keys:
            m = re.fullmatch(r"\s*" + re.escape(k) + r"\s*=\s*([^#]*?)\s*(#.*)?", bare)
            if m:
                found.add(k)
                if m.group(1) != v:
                    lines[i] = f"{k} = {v}" + ("\r" if line.endswith("\r") else "")
    out = "\n".join(lines)                          # each line kept its own "\r"
    missing = [f"{k} = {v}" for k, v in keys if k not in found]
    if missing:
        out = nl.join(missing) + nl + out
    return out


def amp_exclude(text, globs):
    """`text` (AutoModpack's server.conf) with each of `globs` in every one-line `exclude: [...]` list (AutoModpack
    writes each group's list on one line); a glob already there, quoted or not, is not added again, and nothing else
    changes. -> the new text (the same string when nothing needed adding), or None when the file has no one-line
    exclude list to add to. The mod's ConfigLines.ampExclude and Configs.ampExclude are the same, byte for byte."""
    lines = text.split("\n")
    found = changed = False
    for i, line in enumerate(lines):
        cr = line.endswith("\r")
        bare = line[:-1] if cr else line
        m = re.fullmatch(r"(\s*exclude\s*[:=]?\s*\[)(.*)(\]\s*)", bare)
        if not m:
            continue
        found = True
        inner = m.group(2)
        for g in globs:
            if re.search(r'(?:^|,)\s*"?' + re.escape(g) + r'"?\s*(?:,|$)', inner):
                continue
            inner = f'"{g}"' if not inner.strip() else inner.rstrip() + f', "{g}"'
            changed = True
        lines[i] = m.group(1) + inner + m.group(3) + ("\r" if cr else "")
    if not found:
        return None
    return "\n".join(lines) if changed else text


def amp_pin(text, mod_id):
    """`text` (AutoModpack's client.conf) with `mod_id` in its one-line `pinned-mod-ids: [...]` list (added, unquoted,
    at the end; an id already there, quoted or not, is not added again), or the key added at the end when the file has
    none; nothing else changes. -> the new text (the same string when nothing needed adding), or None when the list
    spans several lines (left as the player has it). The mod's ConfigLines.ampPin and Configs.ampPin are the same."""
    if not text:
        return f"pinned-mod-ids: [{mod_id}]\n"
    lines = text.split("\n")
    found = changed = False
    for i, line in enumerate(lines):
        cr = line.endswith("\r")
        bare = line[:-1] if cr else line
        m = re.fullmatch(r"(\s*pinned-mod-ids\s*[:=]?\s*\[)(.*)(\]\s*)", bare)
        if not m:
            if re.fullmatch(r"\s*pinned-mod-ids\s*[:=\[].*", bare):
                return None                         # a list over several lines
            continue
        found = True
        inner = m.group(2)
        if re.search(r'(?:^|,)\s*"?' + re.escape(mod_id) + r'"?\s*(?:,|$)', inner):
            continue
        inner = mod_id if not inner.strip() else inner.rstrip() + ", " + mod_id
        lines[i] = m.group(1) + inner + m.group(3) + ("\r" if cr else "")
        changed = True
    if found:
        return "\n".join(lines) if changed else text
    nl = "\r\n" if "\r\n" in text else "\n"
    return text + ("" if text.endswith("\n") else nl) + f"pinned-mod-ids: [{mod_id}]" + nl


def amp_needs_fix(text):
    """True when server.conf can take the exclusion of Moddy Friends and does not have it yet."""
    new = amp_exclude(text, [OWN_JAR])
    return new is not None and new != text


def keys_ok(text, keys):
    return set_keys(text, keys) == text


def read_text(p):
    try:
        return p.read_bytes().decode("utf-8")
    except UnicodeDecodeError:
        return None


def apply_host(game, log=print, prev=None):
    """Writes the host's settings into `game`. -> the state file's `config` list."""
    game = pathlib.Path(game)
    was = {c["path"]: c for c in (prev or {}).get("config") or []}
    out = []
    p = game / E4ALL
    if p.is_file():
        text = read_text(p)
        if text is None:
            log(f"NOTE: {E4ALL} is not UTF-8 text: left as it is (Online Mode stays as e4all has it)")
            out.append({"path": E4ALL, "kind": "keys", "created": bool(was.get(E4ALL, {}).get("created")), "sha256": None})
        else:
            new = set_keys(text, E4ALL_KEYS)
            if new != text:
                write_atomic(p, new.encode("utf-8"))
                log(f"  {E4ALL}: Online Mode on, no welcome message")
            created = bool(was.get(E4ALL, {}).get("created"))
            out.append({"path": E4ALL, "kind": "keys", "created": created,
                        "sha256": was.get(E4ALL, {}).get("sha256") if created else None})
    else:
        data = E4ALL_NEW.encode("utf-8")
        write_atomic(p, data)
        log(f"  {E4ALL}: Online Mode on, no welcome message")
        out.append({"path": E4ALL, "kind": "keys", "created": True, "sha256": sha256(data)})
    p = game / AMP
    if p.is_file():
        rec = was.get(AMP)
        text = read_text(p)
        new = amp_exclude(text, [OWN_JAR]) if text is not None else None
        if new is not None and new != text:
            write_atomic(p, new.encode("utf-8"))
            log(f"  {AMP}: Moddy Friends left out of your friends' pack (they have it already); your other settings are kept")
        elif new is None:
            log(f"NOTE: {AMP} has no one-line exclude list: AutoModpack's settings are left as you have them, "
                "and your friends' pack may carry Moddy Friends (AutoModpack then warns them it is not on Modrinth)")
        elif not (rec and rec.get("created")):
            log(f"NOTE: {AMP} is already there: AutoModpack's settings are left as you have them")
        out.append(rec if rec else {"path": AMP, "kind": "file", "created": False, "sha256": None})
    else:
        data = AMP_NEW.encode("utf-8")
        write_atomic(p, data)
        log(f"  {AMP}: AutoModpack sends your friends every mod in your mods folder")
        out.append({"path": AMP, "kind": "file", "created": True, "sha256": sha256(data)})
    out.append(apply_player(game, log, prev))
    return out


def apply_player(game, log=print, prev=None):
    """Pins Moddy Friends in AutoModpack's client.conf (host and friend alike). -> its state file `config` entry."""
    game = pathlib.Path(game)
    rec = {c["path"]: c for c in (prev or {}).get("config") or []}.get(AMP_CLIENT)
    p = game / AMP_CLIENT
    if p.is_file():
        text = read_text(p)
        new = amp_pin(text, OWN_ID) if text is not None else None
        if new is None:
            log(f"NOTE: {AMP_CLIENT} has no one-line pinned-mod-ids list: left as you have it, and AutoModpack may move "
                "Moddy Friends out of mods/ the first time it installs a friend's pack (repair puts it back)")
        elif new != text:
            write_atomic(p, new.encode("utf-8"))
            log(f"  {AMP_CLIENT}: AutoModpack keeps Moddy Friends in your mods folder; your other settings are kept")
        return rec if rec else {"path": AMP_CLIENT, "kind": "pin", "created": False, "sha256": None}
    data = AMP_CLIENT_NEW.encode("utf-8")
    write_atomic(p, data)
    log(f"  {AMP_CLIENT}: AutoModpack keeps Moddy Friends in your mods folder")
    return {"path": AMP_CLIENT, "kind": "pin", "created": True, "sha256": sha256(data)}


def pin_needs_fix(text):
    new = amp_pin(text, OWN_ID)
    return new is not None and new != text


def to_fix(game, st):
    """The recorded settings that repair would put back: our e4all keys when they say something else (or the file is
    gone), a file this installer made that is gone."""
    game = pathlib.Path(game)
    out = []
    for c in st.get("config") or []:
        p = game / c["path"]
        if c["kind"] == "keys":
            text = read_text(p) if p.is_file() else ""
            if text is not None and not (p.is_file() and keys_ok(text, E4ALL_KEYS)):
                out.append(c["path"])
        elif c.get("created") and not p.exists():
            out.append(c["path"])
        elif c["path"] == AMP and p.is_file():
            text = read_text(p)
            if text is not None and amp_needs_fix(text):
                out.append(c["path"])
        elif c["path"] == AMP_CLIENT and p.is_file():
            text = read_text(p)
            if text is not None and pin_needs_fix(text):
                out.append(c["path"])
    return out


def repair(game, st, log=print):
    game = pathlib.Path(game)
    for path in to_fix(game, st):
        p = game / path
        if path == E4ALL:
            if p.is_file():
                write_atomic(p, set_keys(read_text(p), E4ALL_KEYS).encode("utf-8"))
            else:
                write_atomic(p, E4ALL_NEW.encode("utf-8"))
        elif path == AMP:
            write_atomic(p, (amp_exclude(read_text(p), [OWN_JAR]) if p.is_file() else AMP_NEW).encode("utf-8"))
        elif path == AMP_CLIENT:
            write_atomic(p, (amp_pin(read_text(p), OWN_ID) if p.is_file() else AMP_CLIENT_NEW).encode("utf-8"))
        log(f"  put back {path}")


def uninstall(game, st, log=print):
    """Deletes each file this installer made that is still byte for byte what it wrote; leaves everything else."""
    game = pathlib.Path(game)
    for c in st.get("config") or []:
        p = game / c["path"]
        if c.get("created") and c.get("sha256") and p.is_file() and sha256(p.read_bytes()) == c["sha256"]:
            p.unlink()
            log(f"  removed {c['path']} (nothing had changed it)")


def check_entry(c):
    """A `config` entry is trusted only as far as this checks: one of the three paths, its kind, a hash or null."""
    return (isinstance(c, dict) and c.get("path") in PATHS and c.get("kind") == KINDS[c["path"]]
            and isinstance(c.get("created"), bool)
            and (c.get("sha256") is None or (isinstance(c["sha256"], str) and re.fullmatch(r"[0-9a-f]{64}", c["sha256"]))))
