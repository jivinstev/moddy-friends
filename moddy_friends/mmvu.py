"""The vendored mc-mod-version-upgrade tools (vendor/mmvu, MIT), loaded once.

    PI  player-install.py   place(), ensure_game(), add_profile(), Ask, Refuse, vkey
    RI  real-install.py     http_get, sha_file, add_profiles, default folders
    IP  install-port.py     jar_modids, neoforge_installed
    FM  find-minecraft.py   the official launcher's folder, the third-party launchers' instance folders
"""
import importlib.util, pathlib, sys

VENDOR = pathlib.Path(__file__).resolve().parent.parent / "vendor" / "mmvu"


def _load(name, file):
    if name in sys.modules:
        return sys.modules[name]
    spec = importlib.util.spec_from_file_location(name, VENDOR / file)
    m = importlib.util.module_from_spec(spec)
    sys.modules[name] = m
    spec.loader.exec_module(m)
    return m


PI = _load("mmvu_player_install", "player-install.py")
RI = PI.RI
IP = PI.IP
FM = IP._find_minecraft()
