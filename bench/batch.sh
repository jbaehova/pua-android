#!/usr/bin/env bash
# Runs several tasks for one tool in order: batch.sh <tool> <task>...
# Several transports (USB and Wi-Fi) make plain adb calls ambiguous: pin one phone, preferring USB.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
cd "$(dirname "$0")"
tool=$1; shift
# A Mac that goes to sleep mid-run freezes the agent and the tools, and the task reads as taking minutes.
command -v caffeinate > /dev/null && caffeinate -i -w $$ &
for t in "$@"; do
  echo "=== $tool $t $(date +%H:%M:%S)"
  # A mistyped task id must not pass silently as "the previous result".
  if ! grep -q "\"id\": *\"$t\"" tasks.json; then echo "unknown task $t, skipped" >&2; continue; fi
  node run.mjs "$tool" "$t" > /dev/null 2>&1
  tail -1 results/runs.jsonl | python3 -c "import json,sys; d=json.loads(sys.stdin.read()); print({k: d[k] for k in ['task','exitCode','wallMs','turns','modelCalls','toolCalls','toolResultTextChars','toolResultImages','toolErrors','costUsd','nightModes','answer']})"
  if [[ $t == T5-calendar ]]; then ./calendar-check.sh 1324 --delete; fi
  [[ $tool != pua-android ]] && adb shell input keyevent KEYCODE_HOME
  sleep 2
done
