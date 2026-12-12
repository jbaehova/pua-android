#!/usr/bin/env bash
# Tests the parts of the phone-side server that need neither a phone nor the Android SDK. Needs a JDK.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

javac --release 11 -Xlint:-options -d "$OUT" "$HERE/src/dev/pua/server/RefBook.java" "$HERE/src/dev/pua/server/LabelSearch.java" "$HERE/test/dev/pua/server/ServerTest.java"
java -cp "$OUT" dev.pua.server.ServerTest
