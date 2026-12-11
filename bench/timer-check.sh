#!/usr/bin/env bash
# Cancels a timer that a task left running in the Clock app, through pua-android's CLI on the agent screen, so
# that it cannot ring. Prints what it found.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
p() { "$ROOT/bin/pua-android" "$@"; }
# The tool that just ran may still hold UI automation, and only one program can have it.
"$ROOT/bench/free-automation.sh"
p open Clock > /dev/null
p tap Timer > /dev/null 2>&1
screen=$(p observe)
c=$(echo "$screen" | grep -E 'button "Cancel"' | grep -oE "@e[0-9]+" | head -1)
if [[ -n "$c" ]]; then
  p tap "$c" > /dev/null
  echo "timer: one was still running, cancelled"
elif echo "$screen" | grep -q 'button "Start"'; then
  echo "timer: none running"
else
  echo "timer: could not tell, the Timer tab did not show Start or Cancel" >&2
  p stop > /dev/null 2>&1
  exit 1
fi
p stop > /dev/null
