#!/usr/bin/env python3
"""Stage 3, website -> installer: the invitation a real `host` prints, opened on the PlayModdy site build in headless
Chromium, and the join command that page shows, run.

    SITE_DIST=<the site build's output folder> python3 tests/e2e/install/stage3_site_chain.py [--work DIR] [--name N]

SITE_DIST is the built site (its friends/join.html and friends-join.js); this script serves it on 127.0.0.1 with
`python3 -m http.server` and never builds or changes it. Steps:
  1. `host --dry-run` on a fixture Prism instance (it prints no link: recorded), then a real `host` on it: the link.
  2. The link's origin rewritten to the local server (https://www.moddythewishwatch.com/friends/join#i=<code> ->
     http://127.0.0.1:<port>/friends/join.html#i=<code>), opened in Chromium (Node Playwright: stage3_page.js); the
     page's Linux command is read and the page screenshotted. The host face comes from the account service, which may
     not answer here: then the page shows its own default face, which is fine.
  3. That command is `curl … install.sh | bash -s -- join <code>`. No release exists yet, so the curl|bash bootstrap is
     replaced by what it runs, `java -jar moddy-friends.jar <the arguments after "--">`, plus --minecraft-dir <scratch>, with NO --yes:
     it runs in a pseudo-terminal (`script`) and the "Install it?" question is answered on that terminal, as a player
     does. (Stage 4 runs the real bootstrap.)
  4. The guest's state file and launcher profile match the host's Minecraft, NeoForge and Moddy versions.
"""
import argparse, functools, http.server, json, os, pathlib, re, shlex, shutil, subprocess, sys, threading

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import e2e_common as E  # noqa: E402
import stage2_layouts as S2  # noqa: E402

HERE = pathlib.Path(__file__).resolve().parent


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", default=str(E.DEFAULT_WORK))
    ap.add_argument("--name", default=os.environ.get("E2E_HOST_NAME", "Notch"))
    a = ap.parse_args()
    dist = os.environ.get("SITE_DIST")
    if not dist or not (pathlib.Path(dist) / "friends" / "join.html").is_file():
        print("SITE_DIST must name the built site (a folder with friends/join.html)", file=sys.stderr)
        return 2
    work = pathlib.Path(a.work)
    root = work / "stage3"
    if root.exists():
        shutil.rmtree(root)
    home = root / "home"
    home.mkdir(parents=True)
    c = S2.Checks()
    b = E.load_bundle()
    game, _launcher, _extra = S2.make_layout("prism", home, work)
    env = dict(os.environ, HOME=str(home), XDG_DATA_HOME=str(home / ".local" / "share"))
    run = lambda *args: subprocess.run(E.installer(home) + list(args), env=env, stdin=subprocess.DEVNULL,
                                       capture_output=True, text=True, encoding="utf-8", timeout=1800)
    r = run("host", "--name", a.name, "--yes", "--dry-run")
    c(r.returncode == 0, "host --dry-run exits 0", r.stderr[-300:])
    dry_link = "#i=" in r.stdout
    print(f"   note: host --dry-run {'prints' if dry_link else 'prints NO'} invitation link", flush=True)
    r = run("host", "--name", a.name, "--yes")
    (root / "host.log").write_text(r.stdout + r.stderr, encoding="utf-8")
    link = next((l.strip() for l in r.stdout.splitlines() if "#i=" in l), "")
    if not c(r.returncode == 0 and link.startswith(E.V.JOIN_URL), "real host prints the invitation link", link or r.stderr):
        return 1
    hst = json.loads((game / ".moddy-friends.json").read_text("utf-8"))

    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(dist))
    handler.log_message = lambda *x: None
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    url = f"http://127.0.0.1:{srv.server_address[1]}/friends/join.html#i=" + link.split("#i=", 1)[1]
    shot = work / "shots" / "stage3-join-page.png"
    shot.parent.mkdir(parents=True, exist_ok=True)
    p = subprocess.run(["node", str(HERE / "stage3_page.js"), url, str(shot)], capture_output=True, text=True,
                       encoding="utf-8", timeout=180)
    srv.shutdown()
    if not c(p.returncode == 0, "the page opens in Chromium", p.stderr[-400:]):
        return 1
    page = json.loads(p.stdout.strip().splitlines()[-1])
    (root / "page.json").write_text(json.dumps(page, indent=2), encoding="utf-8")
    c(page["ok_shown"] and not page["bad_shown"], "the page shows the invitation, not the error", page.get("why"))
    c(page["name"] == hst["host"]["name"] and page["mc"] == hst["mc"] and page["neo"] == hst["neoforge"],
      "the page shows the host's name, Minecraft and NeoForge", {k: page[k] for k in ("name", "mc", "neo")})
    c((hst["moddy"] or "none") in (page["moddy"] or "") if hst["moddy"] else "does not come" in page["moddy"],
      "the page states the host's Moddy", page["moddy"])
    print(f"   face: {'loaded ' + str(page['face_src']) if page['face_ok'] else 'default'}; "
          f"failed requests: {page['failed_requests']}", flush=True)
    linux = next((x["text"] for x in page["commands"] if x["label"] == "linux"), None)
    if not c(linux and " join " in linux, "the page shows a Linux join command", page["commands"]):
        return 1
    m = re.search(r"\|\s*(?:ba)?sh -s --\s+(.*)$", linux)
    c(bool(m) and "releases/" in linux, "the command is curl <release>/install.sh | sh -s -- <args>", linux)
    args = shlex.split(m.group(1))
    c(args[:1] == ["join"] and E.V.decode(args[1]) == E.V.decode(link), "its arguments are join + the host's code",
      args[:1])
    mcdir = root / "guest" / ".minecraft"
    mcdir.mkdir(parents=True)
    cmd = " ".join(shlex.quote(x) for x in E.installer() + args +
                   ["--minecraft-dir", str(mcdir)] + E.BUNDLE_DIR)
    with E.game_lock():
        g = subprocess.run(["script", "-qec", cmd, "/dev/null"], input="y\n", capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=1800)
    (root / "join.log").write_text(g.stdout + g.stderr, encoding="utf-8")
    c(g.returncode == 0 and "Done." in g.stdout, "the page's command (no --yes, answered on a terminal) installs",
      (g.stdout + g.stderr)[-500:])
    c("Install it?" in g.stdout, "it asked before installing")
    pid = f"moddy-friends-{hst['host']['name'].lower()}-{hst['mc']}"
    gst = json.loads((mcdir / "instances" / pid / ".moddy-friends.json").read_text("utf-8"))
    prof = json.loads((mcdir / "launcher_profiles.json").read_text("utf-8"))["profiles"][pid]
    c((gst["mc"], gst["neoforge"], gst["moddy"]) == (hst["mc"], hst["neoforge"], hst["moddy"]),
      "guest mc / NeoForge / Moddy = host's", (gst["mc"], gst["neoforge"], gst["moddy"]))
    c(prof["lastVersionId"] == f"neoforge-{hst['neoforge']}", "the guest profile runs the host's NeoForge", prof)
    host_jars = sorted(f["sha256"] for f in hst["files"])
    guest_jars = sorted(f["sha256"] for f in gst["files"])
    c(host_jars == guest_jars, "the guest's jars are the host's, byte for byte")
    (root / "results.json").write_text(json.dumps({"dry_run_prints_link": dry_link, "checks": c.rows,
                                                   "screenshot": str(shot)}, indent=2), encoding="utf-8")
    bad = [x for x in c.rows if not x["ok"]]
    print(f"\nstage 3 {'PASS' if not bad else 'FAIL'} {len(c.rows) - len(bad)}/{len(c.rows)}")
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
