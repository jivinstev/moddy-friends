#!/usr/bin/env python3
"""The e2e workflow's verdict on one harness run (result.json), as Markdown on stdout.

    python3 verdict.py --result OUT/result.json [--control none|broken-join-rule]

--control none              exit 0 when every check passed (SKIPs allowed, at most MAX_SKIPS), else 1.
A run made with --host-mod (result "mode": "host-mod") must have both HOST_MOD_CHECKS.
A run made with --smoke (result "mode": "smoke") must have every check in SMOKE_CHECKS: the smoke runs only what
needs a real signed-in account (tier 2), so a missing one is a check that never ran.
A FAIL listed in KNOWN_ISSUES for the run's Minecraft version is recorded as KNOWN by the harness: reported here with
its issue, never counted as a failure.

--control broken-join-rule  the negative control: the jar under test admits everyone. The run must be RED, and red
                            on the join rule: every check in JOIN_RULE_CHECKS must have FAILED. Exit 1 either way (a
                            control run is never green); the text says whether the harness saw the bug ("the control
                            worked") or did not ("THE CONTROL DID NOT WORK"), and exit 3 for the latter.
Python 3.9, standard library only.
"""
import argparse, json, pathlib, sys

JOIN_RULE_CHECKS = ("join.refused-not-friend", "join.madeup-refused")
MAX_SKIPS = 0          # tier 1 in CI runs through the relay: nothing may be skipped there

# --smoke: the checks it runs, each with what it proves that only a real signed-in account can (tier 2; README.md,
# "What tier 1 does not prove").
SMOKE_CHECKS = {
    "host.opens": "the host's game, signed in for real, opens to friends through e4all's relay",
    "lobby.not-yet": "the real lobby, after its sign-in check, shows the game to no one off the friends list",
    "join.refused-not-friend": "the join rule refuses a real account that is not on the list",
    "join.refused-message-shown": "that account's screen says why: \"You can't join this game.\"",
    "join.add-by-name": "Friends > Add friend finds the friend by name through Mojang's real lookup",
    "lobby.advertised": "once added, the real lobby shows the friend the host's game",
    "join.friend": "the friend joins: the real session's join and hasJoined",
    "log.names-no-one": "real names: no Moddy Friends log line names a player",
}

# --host-mod (result "mode": "host-mod", on demand, never CI): the run must have both, one row per host mod.
HOST_MOD_CHECKS = ("hostmod.synced", "hostmod.removed")

# --friend-bundle (result "mode": "friend-bundle", on demand, never CI): a friend on an older bundle joins with its own
# Moddy and Worlds (F29: the host's pack carries none, so no "not found" risk screen), then plays alone with them; the
# run must reach every one.
FRIEND_BUNDLE_CHECKS = ("friendbundle.joined", "friendbundle.join-versions", "friendbundle.no-risk-screen",
                        "friendbundle.solo", "friendbundle.solo-versions", "friendbundle.no-duplicate")

# A check that fails on a version for a known, filed reason: {check id: {Minecraft version: "#issue: why"}}. The
# harness records such a FAIL as KNOWN. Remove the row in the change that fixes it.
KNOWN_ISSUES = {
    # accepted, not a bug to fix (#34, closed): the friend is refused and the host offered [Add as friend] either way;
    # the relay can close before the refusal's words reach the friend's screen, which then says only "Disconnected"
    "join.refused-message-shown": {"1.21.4": "#34 (accepted): a refused friend can see a bare \"Disconnected\""},
}


def known_issue(cid, mc):
    """-> the issue text when a FAIL of `cid` on Minecraft `mc` is a known issue, else None."""
    return KNOWN_ISSUES.get(cid, {}).get(mc)


def judge(result, control, max_skips=MAX_SKIPS):
    """-> (exit code, lines)."""
    rows = result.get("checks") or []
    by = {r["id"]: r["verdict"] for r in rows}
    failed = [r["id"] for r in rows if r["verdict"] == "FAIL"]
    skipped = [r["id"] for r in rows if r["verdict"] == "SKIP"]
    if control == "broken-join-rule":
        seen = [c for c in JOIN_RULE_CHECKS if by.get(c) == "FAIL"]
        if result.get("control") != "join-rule":
            return 3, ["**THE CONTROL DID NOT WORK**: the run was not made with the broken jar (--break join-rule)."]
        if len(seen) == len(JOIN_RULE_CHECKS):
            return 1, [f"Negative control (join rule turned off): **red, as it must be**. The harness saw the bug: "
                       f"{', '.join(seen)} failed."]
        return 3, [f"**THE CONTROL DID NOT WORK**: with the join rule off, these checks did not fail: "
                   f"{', '.join(c for c in JOIN_RULE_CHECKS if c not in seen)} (verdicts: "
                   f"{', '.join(f'{c}={by.get(c)}' for c in JOIN_RULE_CHECKS)})."]
    if not rows:
        return 1, ["**FAIL**: the run recorded no checks."]
    known = [f"{r['id']} ({r['detail']})" for r in rows if r["verdict"] == "KNOWN"]
    note = [f"Known issues (reported, not failures): {'; '.join(known)}."] if known else []
    if failed:
        return 1, [f"**FAIL**: {len(failed)} check(s) failed: {', '.join(failed)}."] + note
    if result.get("mode") == "smoke":
        missing = [c for c in SMOKE_CHECKS if c not in by]
        if missing:
            return 1, [f"**FAIL**: the smoke did not run {', '.join(missing)}."] + note
    if result.get("mode") == "host-mod":
        missing = [c for c in HOST_MOD_CHECKS if c not in by]
        if missing:
            return 1, [f"**FAIL**: the host-mod run did not reach {', '.join(missing)}."] + note
    if result.get("mode") == "friend-bundle":
        missing = [c for c in FRIEND_BUNDLE_CHECKS if c not in by]
        if missing:
            return 1, [f"**FAIL**: the friend-bundle run did not reach {', '.join(missing)}."] + note
    if len(skipped) > max_skips:
        return 1, [f"**FAIL**: {len(skipped)} check(s) skipped ({', '.join(skipped)}); a CI run may skip none."] + note
    return 0, [f"**PASS**: {len(rows)} checks" + (f", {len(skipped)} skipped" if skipped else "")
               + (f", {len(known)} known issue(s)" if known else "") + "."] + note


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--result", required=True)
    ap.add_argument("--control", default="none", choices=("none", "broken-join-rule"))
    ap.add_argument("--max-skips", type=int, default=MAX_SKIPS)
    a = ap.parse_args(argv)
    p = pathlib.Path(a.result)
    try:
        result = json.loads(p.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        print(f"**FAIL**: no result ({p.name} is missing or unreadable): the harness did not finish.")
        return 1
    code, lines = judge(result, a.control, a.max_skips)
    print("\n".join(lines))
    return code


if __name__ == "__main__":
    sys.exit(main())
