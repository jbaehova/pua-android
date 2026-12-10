#!/usr/bin/env bash
# Runs the same tasks through several tools, one after another, and cleans the phone up after each.
# Usage: bench/compare.sh [--tasks "T21-wiki T36-web-form"] <tool>[:<agent>]...
#   bench/compare.sh mobile-mcp android-pilot pua-android         # the six everyday tasks, through Claude Code
#   bench/compare.sh maestro:codex pua-android:codex              # the same through Codex
# A tool is a file name in mcp/ without .json. Maestro needs its CLI on PATH, Appium needs ANDROID_HOME to name
# an SDK folder that has platform-tools in it. See README.md for what each tool puts on the phone.
#
# The other tools work on the owner's screen: the phone has to be awake and unlocked, and it is busy until this
# ends. The screen is kept on while the runs last and the setting is put back.
cd "$(dirname "$0")"
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
export MAESTRO_CLI_NO_ANALYTICS=1
tasks="T6-calculator T3-dark-mode T2-timer T5-calendar T1-alarm T4-note"
if [[ ${1:-} == --tasks ]]; then tasks=$2; shift 2; fi
[[ $# -gt 0 ]] || { sed -n '2,5p' "$0" >&2; exit 2; }

hidden_before=$(adb shell settings get global hidden_api_policy | tr -d '\r')
adb shell svc power stayon usb
restore() {
  ./free-automation.sh
  # Appium sets three settings for its driver and leaves them. They go only when they were not there before.
  if [[ $hidden_before == null ]]; then
    adb shell 'for k in hidden_api_policy hidden_api_policy_p_apps hidden_api_policy_pre_p_apps; do settings delete global $k; done' > /dev/null
  fi
  adb shell svc power stayon false
  adb shell input keyevent KEYCODE_HOME
}
trap restore EXIT
for spec in "$@"; do
  tool=${spec%%:*}; agent=${spec#*:}; [[ $agent == "$spec" ]] && agent=claude
  echo "##### $tool $agent $(date +%H:%M:%S)"
  RUN_ARGS="--agent $agent ${RUN_ARGS:-}" ./batch.sh "$tool" $tasks
  ./cleanup.sh
  # The next tool must start from a clean phone, and a test alarm must never stay: when the cleanup could not
  # reach the phone or the alarm is still there, stop here and say so.
  clock=$(../bin/pua-android open Clock 2>&1; ../bin/pua-android tap Alarm 2>&1; ../bin/pua-android observe 2>&1)
  ../bin/pua-android stop > /dev/null 2>&1
  if ! grep -q 'button "Add alarm"' <<< "$clock"; then
    echo "##### stopped after $tool: the cleanup could not read the Clock app. Check the phone for the 07:30 test alarm" >&2; exit 1
  fi
  if grep -q 'group "07:30 , Every Monday' <<< "$clock"; then
    echo "##### stopped after $tool: the 07:30 test alarm is still on the phone" >&2; exit 1
  fi
done
echo "##### done $(date +%H:%M:%S)"
