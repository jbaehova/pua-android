#!/usr/bin/env bash
# Runs the six tasks several times for one tool, cleaning up the phone after each round.
# Usage: bench/repeat.sh <tool> <rounds>
# Several transports (USB and Wi-Fi) make plain adb calls ambiguous: pin one phone, preferring USB.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
cd "$(dirname "$0")"
tool=$1; rounds=${2:-3}
# Keep the screen on while the runs last, and always put the setting back.
adb shell svc power stayon usb
trap 'adb shell svc power stayon false' EXIT
for i in $(seq 1 "$rounds"); do
  echo "##### round $i"
  ./batch.sh "$tool" T6-calculator T3-dark-mode T2-timer T5-calendar T1-alarm T4-note
  ./cleanup.sh
done
