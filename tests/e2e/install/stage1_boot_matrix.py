#!/usr/bin/env python3
"""Stage 1, the boot matrix: for each Minecraft version in the bundle, a REAL `java -jar moddy-friends.jar join <code>` into a scratch
official-launcher folder, then an offline TEST boot of the profile it made (tests only: see e2e_common.py).

    python3 tests/e2e/install/stage1_boot_matrix.py [--versions 1.21.8,26.3] [--work DIR] [--quickplay]
                                                     [--worlds isle,arena] [--timeout 900]

Per version:
  1. join: an invitation for the bundle's NeoForge and its Moddy full release (or none), run as a player runs it,
     with --yes and --minecraft-dir <work>/dotminecraft (one folder for every version, as a friend who joins several
     hosts has). Timed; the folder's growth is the download.
  2. first-play fill: what the Minecraft Launcher downloads on the first Play (vanilla libraries, assets), done here by
     the vendored player-install's ensure_game(full=True). Timed and sized apart from the join.
  3. boot: the profile's game folder with NeoForge, offline, under Xvfb; pass = title screen (or, with --quickplay, a
     singleplayer world), no crash report, and every mod id of every jar the join installed in the loaded mod list.
     A screenshot lands in <work>/shots/.

Writes <work>/stage1/<mc>/ (join log, boot logs) and <work>/stage1/results.json; prints the table. Re-running skips
nothing: a second join is a repair (fast), the fill finds its files.
"""
import argparse, json, pathlib, sys, time

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import e2e_common as E  # noqa: E402
from moddy_friends.net import Net  # noqa: E402


def one(b, mc, work, a, log):
    res = {"mc": mc, "neoforge": b["versions"][mc]["neoforge"]}
    out = work / "stage1" / mc
    out.mkdir(parents=True, exist_ok=True)
    mcdir = work / "dotminecraft"
    mcdir.mkdir(parents=True, exist_ok=True)
    worlds = [w for w in (a.worlds or "").split(",") if w]
    code = E.invitation(b, mc, worlds=worlds)
    inv = E.V.decode(code)
    res["moddy"] = inv["moddy"]
    res["worlds"] = inv["worlds"]
    log(f"== {mc}: NeoForge {inv['neo']}, Moddy {inv['moddy']}, worlds {inv['worlds']}")
    before = E.du(mcdir)
    with E.game_lock(log):        # NeoForge's installer runs Java: not beside another worker's game
        rc, text, secs = E.friends(["join", code, "--minecraft-dir", str(mcdir), "--yes"])
    (out / "join.log").write_text(text, encoding="utf-8")
    res.update(join_rc=rc, join_seconds=round(secs), join_bytes=E.du(mcdir) - before)
    log(f"   join: exit {rc} in {secs:.0f}s, +{E.mb(res['join_bytes'])}")
    if rc != 0:
        res.update(verdict="FAIL", detail="join: " + text.strip().splitlines()[-1][:300])
        return res
    st = json.loads((mcdir / "instances" / f"moddy-friends-e2ehost-{mc}" / ".moddy-friends.json").read_text("utf-8"))
    game = mcdir / "instances" / st["profile"]
    prof = json.loads((mcdir / "launcher_profiles.json").read_text("utf-8"))["profiles"].get(st["profile"])
    res["profile"] = prof
    vid = prof["lastVersionId"]
    before = E.du(mcdir)
    t0 = time.time()
    _vid, comp = E.PI.ensure_game(Net(), E.RI.Plat.host(), mcdir, mc, inv["neo"], False, lambda *x, **k: None,
                                  full=True)
    res.update(fill_seconds=round(time.time() - t0), fill_bytes=E.du(mcdir) - before)
    log(f"   first-play fill: {res['fill_seconds']}s, +{E.mb(res['fill_bytes'])}")
    ids = E.jar_ids(game / "mods")
    res["jars"] = ids
    want = E.expected_ids(inv)
    res["want_modids"] = want
    extra, done = (), None
    if a.quickplay:
        extra = ("--quickPlaySingleplayer", "E2E World")
        done = lambda t: "joined the game" in t or "Saving chunks for level" in t or "Starting integrated" in t
    r = E.boot(mcdir, vid, comp, game, want, out / "boot", work / "shots" / f"stage1-{mc}{'-world' if a.quickplay else ''}.png",
               timeout=a.timeout, extra_game_args=extra, done=done, log=log)
    res.update(boot_seconds=r["seconds"], verdict=r["verdict"], detail=r["detail"], shot=r["shot"],
               loaded_ours=[m for m in want if m in r.get("loaded", [])], log_dir=r.get("log_dir"))
    log(f"   boot: {r['verdict']} in {r['seconds']}s -- {r['detail']}")
    return res


def main():
    b = E.load_bundle()
    order = ["1.21.8"] + [v for v in E.V.sorted_mc(b["versions"]) if v != "1.21.8"]
    ap = argparse.ArgumentParser()
    ap.add_argument("--versions", default=",".join(order))
    ap.add_argument("--work", default=str(E.DEFAULT_WORK))
    ap.add_argument("--worlds", default="")
    ap.add_argument("--quickplay", action="store_true")
    ap.add_argument("--timeout", type=int, default=900)
    a = ap.parse_args()
    work = pathlib.Path(a.work)
    resf = work / "stage1" / "results.json"
    allres = json.loads(resf.read_text("utf-8")) if resf.is_file() else {}
    for mc in [v for v in a.versions.split(",") if v]:
        key = mc + ("+world" if a.quickplay else "") + (f"+{a.worlds}" if a.worlds else "")
        try:
            allres[key] = one(b, mc, work, a, lambda *x, **k: print(*x, flush=True))
        except Exception as e:  # noqa: BLE001 - one version's failure is a row, not the end of the matrix
            allres[key] = {"mc": mc, "verdict": "ERROR", "detail": f"{type(e).__name__}: {e}"}
            print(f"   ERROR {e}", flush=True)
        resf.parent.mkdir(parents=True, exist_ok=True)
        resf.write_text(json.dumps(allres, indent=2, default=str), encoding="utf-8")
    print("\n| version | mods loaded | result | join s | fill s | boot s | join MB | fill MB |")
    print("|---|---|---|---|---|---|---|---|")
    for k, r in allres.items():
        print(f"| {k} | {', '.join(r.get('loaded_ours', []))} | {r.get('verdict')} | {r.get('join_seconds', '')} | "
              f"{r.get('fill_seconds', '')} | {r.get('boot_seconds', '')} | "
              f"{round(r.get('join_bytes', 0) / 1e6)} | {round(r.get('fill_bytes', 0) / 1e6)} |")
    return 0 if all(r.get("verdict") == "PASS" for r in allres.values()) else 1


if __name__ == "__main__":
    sys.exit(main())
