#!/usr/bin/env bash
# Builds the phone-side server into internal/phone/pua-server.jar, which the Go host embeds (a dex jar started with app_process).
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
PLATFORM="$SDK/platforms/android-36/android.jar"
D8="$SDK/build-tools/36.0.0/d8"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
OUT="$HERE/build"

rm -rf "$OUT"
mkdir -p "$OUT/classes"
javac --release 11 -Xlint:-options -cp "$PLATFORM" -d "$OUT/classes" $(find "$HERE/src" -name '*.java')
"$D8" --min-api 30 --lib "$PLATFORM" --output "$OUT" $(find "$OUT/classes" -name '*.class')
(cd "$OUT" && zip -q -X pua-server.jar classes.dex)
cp "$OUT/pua-server.jar" "$ROOT/internal/phone/pua-server.jar"
echo "built internal/phone/pua-server.jar ($(wc -c < "$ROOT/internal/phone/pua-server.jar") bytes)"
