#!/bin/sh
# Moddy: Play with Friends -- starts moddy-friends.jar (next to this script) on a Java this computer already has.
#
#   sh moddy-friends.sh                 the window
#   sh moddy-friends.sh join <code>     any command of the jar (host, join, repair, uninstall, invite, java)
#
# It never downloads a Java. It looks, in this order, for Java 21 or newer:
#   1. the official Minecraft Launcher's own Javas (runtime/java-runtime-* in its folder);
#   2. Prism Launcher's, CurseForge's and the Modrinth App's Javas;
#   3. JAVA_HOME, then the PATH.
# With none, it says so and points to the terminal installer (install.sh), which needs no Java.
# MODDY_FRIENDS_WHICH_JAVA=1 prints the Java it would use, and stops (for tests and for support).
# POSIX sh: runs under macOS's /bin/sh and bash 3.2, and Linux's dash.
set -u
here=$(cd "$(dirname "$0")" && pwd)
jar="$here/moddy-friends.jar"
need=21

# The feature version of the Java home $1 from its release file (21 for "21.0.3", 8 for "1.8.0"); 0 when unknown.
major_of_home() {
    v=$(sed -n 's/^JAVA_VERSION="\{0,1\}\([0-9][0-9._]*\).*/\1/p' "$1/release" 2>/dev/null | head -n 1)
    case "$v" in 1.*) v=${v#1.} ;; esac
    v=${v%%[._]*}
    case "$v" in ''|*[!0-9]*) echo 0 ;; *) echo "$v" ;; esac
}

# The feature version a java executable reports (for a java on the PATH, whose home has no release file).
major_of_exe() {
    v=$("$1" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9._]*\).*/\1/p' | head -n 1)
    case "$v" in 1.*) v=${v#1.} ;; esac
    v=${v%%[._]*}
    case "$v" in ''|*[!0-9]*) echo 0 ;; *) echo "$v" ;; esac
}

found=""
where=""
# try HOME_DIR LABEL: a Java home (its bin/java) that is new enough
try() {
    [ -n "$found" ] && return 0
    [ -x "$1/bin/java" ] || return 0
    m=$(major_of_home "$1")
    if [ "$m" -ge "$need" ] 2>/dev/null; then found="$1/bin/java"; where="$2"; fi
}
# search DIR LABEL: every Java home up to five levels under DIR, newest version first
search() {
    [ -n "$found" ] && return 0
    [ -d "$1" ] || return 0
    list=$(find "$1" -maxdepth 6 -path '*/bin/java' \( -type f -o -type l \) 2>/dev/null | sort)
    best=""; bestm=0
    for exe in $list; do
        h=$(dirname "$(dirname "$exe")")
        m=$(major_of_home "$h")
        if [ "$m" -ge "$need" ] 2>/dev/null && [ "$m" -gt "$bestm" ]; then best="$h"; bestm=$m; fi
    done
    [ -n "$best" ] && try "$best" "$2"
    return 0
}

IFS_SAVE=$IFS
IFS='
'
case "$(uname -s)" in
    Darwin)
        app="$HOME/Library/Application Support"
        search "$app/minecraft/runtime" "the Minecraft Launcher"
        search "$app/PrismLauncher/java" "Prism Launcher"
        search "$HOME/Documents/curseforge/minecraft/Install/runtime" "CurseForge"
        search "$app/com.modrinth.theseus/meta/java_versions" "the Modrinth App"
        ;;
    *)
        share="${XDG_DATA_HOME:-$HOME/.local/share}"
        search "$HOME/.minecraft/runtime" "the Minecraft Launcher"
        search "$share/PrismLauncher/java" "Prism Launcher"
        search "$HOME/curseforge/minecraft/Install/runtime" "CurseForge"
        search "$share/com.modrinth.theseus/meta/java_versions" "the Modrinth App"
        ;;
esac
IFS=$IFS_SAVE
[ -n "${JAVA_HOME:-}" ] && try "$JAVA_HOME" "JAVA_HOME"
if [ -z "$found" ] && command -v java >/dev/null 2>&1; then
    exe=$(command -v java)
    m=$(major_of_exe "$exe")
    if [ "$m" -ge "$need" ] 2>/dev/null; then found="$exe"; where="the PATH"; fi
fi

if [ -z "$found" ]; then
    echo "Moddy: Play with Friends needs Java $need or newer to open its window, and none was found."
    echo "Opening the Minecraft Launcher once installs one; then run this again."
    if [ -f "$here/install.sh" ]; then
        echo "Or use the terminal installer, which needs no Java:  sh \"$here/install.sh\" join <code>  (or host)"
        [ $# -gt 0 ] && exec sh "$here/install.sh" "$@"
    else
        echo "Or use the terminal installer, which needs no Java: see https://github.com/jivinstev/moddy-friends"
    fi
    exit 1
fi
if [ "${MODDY_FRIENDS_WHICH_JAVA:-}" = "1" ]; then
    echo "$found ($where)"
    exit 0
fi
[ -f "$jar" ] || { echo "moddy-friends.jar is not next to this script ($here)"; exit 1; }
exec "$found" -jar "$jar" "$@"
