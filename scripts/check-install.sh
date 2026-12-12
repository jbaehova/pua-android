#!/bin/sh
# Runs install.sh into an empty folder and checks that what it put there runs and is the version asked for. CI runs
# this on Linux and macOS. PUA_ANDROID_VERSION picks a release, as it does for install.sh.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT INT TERM
export PUA_ANDROID_INSTALL_DIR="$dir/new folder/bin"

# The documented command pipes the script into sh, so this does too.
sh < "$here/install.sh"
got=$("$PUA_ANDROID_INSTALL_DIR/pua-android" --version)
case "$got" in
  *"${PUA_ANDROID_VERSION:-v}"*) ;;
  *) echo "installed \"$got\", expected ${PUA_ANDROID_VERSION:-a release version}" >&2; exit 1 ;;
esac

# A second run replaces the first, and nothing else is left in the folder.
sh < "$here/install.sh" > /dev/null
left=$(ls -A "$PUA_ANDROID_INSTALL_DIR")
[ "$left" = pua-android ] || { echo "left in the folder: $left" >&2; exit 1; }

# A release that does not exist is an error and leaves the installed one alone.
if PUA_ANDROID_VERSION=v0.0.0-none sh < "$here/install.sh" > /dev/null 2>&1; then
  echo "installing a release that does not exist did not fail" >&2
  exit 1
fi
[ "$("$PUA_ANDROID_INSTALL_DIR/pua-android" --version)" = "$got" ] || { echo "a failed install changed the installed one" >&2; exit 1; }
echo "ok: $got"
