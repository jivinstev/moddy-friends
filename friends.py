#!/usr/bin/env python3
"""Moddy: Play with Friends -- the installer.

    friends.py host [--instance DIR] [--name NAME] [--no-moddy] [--worlds isle,arena] [--bundle ID]
                    [--minecraft-dir DIR] [--yes] [--dry-run]
    friends.py join <code or link> [--minecraft-dir DIR] [--yes] [--dry-run]
    friends.py repair [--instance DIR] [--minecraft-dir DIR] [--yes] [--dry-run]
    friends.py uninstall [--instance DIR] [--minecraft-dir DIR] [--yes] [--dry-run]
    friends.py invite --decode <code or link>
    friends.py friends list | add NAME | remove NAME

host       adds the pinned multiplayer mods (e4all, Simple Voice Chat, AutoModpack) and Moddy to one of your NeoForge
           instances, sets e4all's Online Mode on and what AutoModpack sends, and prints an invitation link.
join       makes a new, separate Minecraft Launcher profile "Play with <host>" with the host's Minecraft, NeoForge and
           the mods that connect it (AutoModpack brings the host's other mods when you join). Running it again with
           the same code repairs that install.
repair     puts back any file this installer installed that is missing or changed.
uninstall  moves the files this installer installed to mods-removed-moddy-friends/ and puts back any jar it had moved
           to mods-replaced/ (worlds and other mods stay).
invite     prints what an invitation says.
friends    your friends list (only friends on it can join the games you host): list it, add a friend by their Java
           name (checked with Mojang), remove one by name or account id.

host --dry-run prints the invitation link it would produce, labelled as a dry run.
Exit 0 = done (or, with --dry-run, planned); 1 = refused or failed, with the reason; 2 = usage.
Python 3.9+, standard library only. It never starts the game.
"""
import argparse, json, pathlib, sys

HERE = pathlib.Path(__file__).resolve().parent
if str(HERE) not in sys.path:      # Windows' embeddable Python leaves the script's folder off sys.path
    sys.path.insert(0, str(HERE))

from moddy_friends import core, invite, state  # noqa: E402
from moddy_friends.net import Net  # noqa: E402


def make_parser():
    ap = argparse.ArgumentParser(prog="friends.py", description="Play modded Minecraft (NeoForge) with friends.")
    sub = ap.add_subparsers(dest="cmd", required=True)

    def common(p, instance=True):
        if instance:
            p.add_argument("--instance", help="the instance's folder (default: found and asked)")
        p.add_argument("--minecraft-dir", help="the official Minecraft Launcher's folder (default: its usual place)")
        p.add_argument("--yes", "-y", action="store_true", help="take every default, ask nothing")
        p.add_argument("--dry-run", action="store_true", help="show the plan, write nothing")

    h = sub.add_parser("host", help="add the multiplayer mods to your instance and get an invitation link")
    common(h)
    h.add_argument("--name", help="your Minecraft Java Edition name (asked when not given)")
    h.add_argument("--no-moddy", action="store_true", help="leave Moddy out")
    h.add_argument("--worlds", help="Moddy Worlds to add: isle, arena or isle,arena")
    h.add_argument("--bundle", help="a bundle id (default: the newest this installer carries)")
    j = sub.add_parser("join", help="install a friend's invitation as a new launcher profile")
    j.add_argument("code", help="the invitation code, or the whole invitation link")
    common(j, instance=False)
    for name, text in (("repair", "put back missing or changed files this installer installed"),
                       ("uninstall", "move this installer's files out of an instance")):
        common(sub.add_parser(name, help=text))
    i = sub.add_parser("invite", help="print what an invitation says")
    i.add_argument("--decode", required=True, metavar="CODE")
    f = sub.add_parser("friends", help="your friends list: list, add NAME, remove NAME")
    f.add_argument("action", choices=("list", "add", "remove"))
    f.add_argument("who", nargs="?", metavar="NAME", help="a Java name (remove also takes an account id)")
    f.add_argument("--friends-file", help=argparse.SUPPRESS)     # the tests' file (default: this computer user's)
    return ap


def run(a, net=None, ask=None, log=print, **kw):
    net = net or Net()
    ask = ask or core.PI.Ask(getattr(a, "yes", False), out=log)
    if a.cmd == "invite":
        log(json.dumps(invite.decode(a.decode), indent=2))
        return 0
    if a.cmd == "friends":
        return core.friends_cmd(a, net, log, a.friends_file)
    fn = {"host": core.host, "join": core.join, "repair": core.repair, "uninstall": core.uninstall}[a.cmd]
    takes = {"host": ("roots", "bundle_dir"), "join": ("game", "plat", "bundle_dir"), "repair": ("roots",),
             "uninstall": ("roots",)}[a.cmd]     # test seams: fake launcher folders, bundles, NeoForge step
    return fn(a, net, ask, log, **{k: v for k, v in kw.items() if k in takes})


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):    # a mod's name from Modrinth can be any text; a cp1252 console prints `?`
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(errors="replace")
    a = make_parser().parse_args(sys.argv[1:] if argv is None else argv)
    try:
        return run(a)
    except (core.Refuse, invite.BadInvite, state.BadState) as e:
        print(f"moddy-friends: {e}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\nmoddy-friends: stopped", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
