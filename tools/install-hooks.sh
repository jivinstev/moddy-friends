#!/usr/bin/env bash
# Run once per clone: git then runs tools/git-hooks/pre-commit (secret, leak, licence and bundle checks on what you
# stage) before every commit and tools/git-hooks/pre-push (the same over every new commit) before every push.
#
#   ./tools/install-hooks.sh                    built-in rules only (what any contributor gets)
#   ./tools/install-hooks.sh --forbidden FILE   also refuse the names in a forbidden list kept OUTSIDE this
#                                               repository (or set FORBIDDEN_NAMES_FILE in your environment)
set -euo pipefail
top="$(git rev-parse --show-toplevel)"
case "${1:-}" in
    "") ;;
    --forbidden)
        f="$(cd "$(dirname "${2:?--forbidden needs a file}")" && pwd)/$(basename "$2")"
        [ -f "$f" ] || { echo "install-hooks: no such forbidden list: $f" >&2; exit 2; }
        case "$f" in "$top"/*) echo "install-hooks: the forbidden list must live outside this repository" >&2; exit 2 ;; esac
        git -C "$top" config friends.forbidden "$f" ;;
    *) echo "install-hooks: unknown argument $1" >&2; exit 2 ;;
esac
chmod +x "$top/tools/git-hooks/pre-commit" "$top/tools/git-hooks/pre-push" "$top/tools/git-hooks/commit-msg" 2>/dev/null || true   # compat-ok: Windows has no mode bits
git -C "$top" config core.hooksPath tools/git-hooks
echo "install-hooks: pre-commit, commit-msg and pre-push secret, leak, licence and bundle checks on in $top$(git -C "$top" config --get friends.forbidden >/dev/null && echo ' (with a forbidden list)')"
