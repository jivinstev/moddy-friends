#!/usr/bin/env python3
"""The e2e workflow's verdict on one harness run (result.json), as Markdown on stdout.

    python3 verdict.py --result OUT/result.json [--control none|broken-join-rule]

--control none              exit 0 when every check passed (SKIPs allowed, at most MAX_SKIPS), else 1.
--control broken-join-rule  the negative control: the jar under test admits everyone. The run must be RED, and red
                            on the join rule: every check in JOIN_RULE_CHECKS must have FAILED. Exit 1 either way (a
                            control run is never green); the text says whether the harness saw the bug ("the control
                            worked") or did not ("THE CONTROL DID NOT WORK"), and exit 3 for the latter.
Python 3.9, standard library only.
"""
import argparse, json, pathlib, sys

JOIN_RULE_CHECKS = ("join.refused-not-friend", "join.madeup-refused")
MAX_SKIPS = 0          # tier 1 in CI runs through the relay: nothing may be skipped there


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
    if failed:
        return 1, [f"**FAIL**: {len(failed)} check(s) failed: {', '.join(failed)}."]
    if len(skipped) > max_skips:
        return 1, [f"**FAIL**: {len(skipped)} check(s) skipped ({', '.join(skipped)}); a CI run may skip none."]
    return 0, [f"**PASS**: {len(rows)} checks" + (f", {len(skipped)} skipped" if skipped else "") + "."]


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
