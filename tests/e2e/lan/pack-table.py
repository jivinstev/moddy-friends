#!/usr/bin/env python3
"""The pack-fix table from cases-pack.sh's evidence: one row per case.   python3 pack-table.py [OUT_DIR]
Reads <OUT>/pack-*/result.json (run-pair.py's summary of both logs). "art" is not judged here: look at the guest's
screenshots (shots/guest-025s.png, after the pack prompt was answered at 12 s)."""
import json, os, pathlib, sys

out = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else
                   os.environ.get("LAN_E2E_OUT", pathlib.Path.home() / "lan-e2e" / "out"))
print("| case | guest joined | pack pushed | URL | moved to LAN | guest download | guest disconnected |")
print("|---|---|---|---|---|---|---|")
for f in sorted(out.glob("pack-*/result.json")):
    r = json.loads(f.read_text(encoding="utf-8"))
    pub = r.get("host.pack_published") or [""]
    moved = r.get("host.pack_moved") or []
    url = moved[0].split(" to ")[1].split(" ")[0] if moved else (pub[0].split(" at ")[-1] if pub[0] else "-")
    fail = [x for x in r.get("guest.pack_download_fail", []) if "Failed to download http" in x]
    pushed = bool(r.get("host.pack_offered"))
    dl = "-" if not pushed else ("FAILED (" + fail[0].split("download ")[-1][:40] + ")" if fail else "no failure logged")
    disc = "; ".join(x[:90] for x in r.get("guest.disconnected", [])) or "no"
    print(f"| {r['case']} | {r.get('guest_joined')} | {'yes' if pushed else 'no'} | {url if pushed else '-'} | "
          f"{'yes' if moved else 'no'} | {dl} | {disc} |")
