#!/usr/bin/env bash
# Builds the phone-side server into internal/phone/pua-server.jar, which the Go host embeds (a dex jar started with app_process).
# With --check it leaves that file alone and fails when the code in it is not what the sources build to. CI runs
# it that way, so a jar that was not rebuilt, or that holds something else, does not get in.
set -euo pipefail

CHECK=
if [ "${1:-}" = --check ]; then CHECK=1; fi

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
PLATFORM="$SDK/platforms/android-36/android.jar"
D8="$SDK/build-tools/36.0.0/d8"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
OUT="$HERE/build"

rm -rf "$OUT"
mkdir -p "$OUT/classes"
javac --release 11 -Xlint:-options -cp "$PLATFORM" -d "$OUT/classes" $(find "$HERE/src" -name '*.java' | LC_ALL=C sort)
"$D8" --min-api 30 --lib "$PLATFORM" --output "$OUT" $(find "$OUT/classes" -name '*.class' | LC_ALL=C sort)
if [ -n "$CHECK" ]; then
  # The code is compared and not the archive around it, which holds the time of the build.
  if unzip -p "$ROOT/internal/phone/pua-server.jar" classes.dex | cmp - "$OUT/classes.dex"; then
    echo "internal/phone/pua-server.jar holds what server/src builds to"
    exit 0
  fi
  echo "internal/phone/pua-server.jar is not what server/src builds to. Run \"make server\" (JDK 17, build-tools 36.0.0, platform android-36) and commit the jar" >&2
  exit 1
fi
(cd "$OUT" && zip -q -X pua-server.jar classes.dex)
cp "$OUT/pua-server.jar" "$ROOT/internal/phone/pua-server.jar"
echo "built internal/phone/pua-server.jar ($(wc -c < "$ROOT/internal/phone/pua-server.jar") bytes)"
