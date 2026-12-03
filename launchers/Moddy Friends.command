#!/bin/sh
# Moddy: Play with Friends, for macOS: double-click to open the window. It runs moddy-friends.sh beside it, which finds a
# Java this Mac already has (the Minecraft Launcher's first) and never downloads one.
exec sh "$(cd "$(dirname "$0")" && pwd)/moddy-friends.sh" "$@"
