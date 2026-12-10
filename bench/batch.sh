#!/usr/bin/env bash
# Runs several tasks for one tool in order: batch.sh <tool> <task>...
# RUN_ARGS goes to run.mjs as it is: RUN_ARGS="--agent codex" runs the tasks through Codex.
# Several transports (USB and Wi-Fi) make plain adb calls ambiguous: pin one phone, preferring USB.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
cd "$(dirname "$0")"
tool=$1; shift
# A Mac that goes to sleep mid-run freezes the agent and the tools, and the task reads as taking minutes.
command -v caffeinate > /dev/null && caffeinate -i -w $$ &
# A helper left by another tool would keep this one from reading the screen.
./free-automation.sh
for t in "$@"; do
  # A phone that has locked or gone to sleep takes no touches, and every further task would light its lock
  # screen for nothing: stop here and leave it alone.
  state=${PHONE_STATE_FOR_TEST:-$(adb shell 'dumpsys power 2> /dev/null | grep -m1 mWakefulness=; dumpsys window 2> /dev/null | grep -m1 isKeyguardShowing' 2> /dev/null | tr -d '\r' | tr '\n' ' ')}
  if [[ $state != *mWakefulness=Awake* || $state != *isKeyguardShowing=false* ]]; then
    echo "stopped before $t: the phone is locked, asleep or not connected ($state)" >&2
    break
  fi
  echo "=== $tool $t $(date +%H:%M:%S)"
  # A mistyped task id must not pass silently as "the previous result".
  if ! grep -q "\"id\": *\"$t\"" tasks.json; then echo "unknown task $t, skipped" >&2; continue; fi
  node run.mjs "$tool" "$t" ${RUN_ARGS:-} > /dev/null 2>&1
  tail -1 results/runs.jsonl | python3 -c "import json,sys; d=json.loads(sys.stdin.read()); print({k: d[k] for k in ['task','exitCode','wallMs','turns','modelCalls','toolCalls','toolResultTextChars','toolResultImages','toolErrors','costUsd','nightModes','answer']})"
  if [[ $t == T5-calendar ]]; then ./calendar-check.sh 1324 --delete; fi
  # A tool on the owner's screen starts the real timer aloud: if the agent did not cancel it, it must not ring.
  if [[ $t == T2-timer && $tool != pua-android ]] && ! ./timer-check.sh; then
    echo "stopped after $t: the timer could not be checked, so nothing more is started" >&2
    break
  fi
  [[ $tool != pua-android ]] && adb shell input keyevent KEYCODE_HOME
  sleep 2
done
