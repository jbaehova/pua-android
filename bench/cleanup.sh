#!/usr/bin/env bash
# Removes what the baseline tasks leave on the phone, using pua-android's own CLI on the agent screen:
# the "장보기 목록" and "쿠팡 메모" Keep notes (also from Trash), the 07:30 weekday alarm, and "pua 테스트"
# calendar events. The KakaoTalk test message from T10 is not removed here.
# It only touches items with those exact names. It never empties Keep's whole Trash.
# Usage: bench/cleanup.sh [calendar-baseline-id]
# Several transports (USB and Wi-Fi) make plain adb calls ambiguous: pin one phone, preferring USB.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PUA="$ROOT/bin/pua-android"
[[ -x "$PUA" ]] || { echo "build the host first: make build (or go build -o bin/ ./cmd/pua-android)" >&2; exit 1; }
p() { "$PUA" "$@"; }
ref() { grep -E "$1" | grep -oE "@e[0-9]+" | head -1; }

# Keep: delete every note the tasks create ("장보기 목록" lists, "쿠팡 메모" text notes), then delete each one
# forever from Trash.
KEEP_NOTES='group "(List|Text) note\. (장보기 목록|쿠팡 메모|pua 임시 메모)'
for round in 1 2 3 4; do
  n=$(p open "Google Keep" | ref "$KEEP_NOTES")
  [[ -z "$n" ]] && break
  p long-press "$n" > /dev/null
  m=$(p observe | ref 'More options'); d=$(p tap "$m" | ref 'text "Delete"'); c=$(p tap "$d" | ref 'button "Delete"')
  p tap "$c" > /dev/null
  echo "keep: moved a note to Trash"
done
drawer=$(p observe | ref 'Open navigation drawer'); p tap "$drawer" > /dev/null
t=$(p observe | ref 'text "Trash"'); p tap "$t" > /dev/null
for round in 1 2 3 4; do
  n=$(p observe | ref "$KEEP_NOTES")
  [[ -z "$n" ]] && break
  p long-press "$n" > /dev/null
  m=$(p observe | ref 'More options'); f=$(p tap "$m" | ref 'Delete forever'); c=$(p tap "$f" | ref 'button "Delete"')
  p tap "$c" > /dev/null
  echo "keep: deleted a note forever"
done

# Clock: delete the 07:30 weekday alarm. The selection bar only appears after the checkbox is toggled.
for round in 1 2 3; do
  # Clock opens on the tab that was used last, so go to the alarm list first.
  p open Clock > /dev/null
  p tap Alarm > /dev/null 2>&1 || true
  a=$(p observe | ref 'group "07:30 , Every Monday')
  [[ -z "$a" ]] && break
  p long-press "$a" > /dev/null
  cb=$(p observe | ref 'checkbox "07:30')
  p tap "$cb" > /dev/null; p tap "$cb" > /dev/null
  if [[ "$(p observe | grep -c 'text "1 selected"')" != "1" ]]; then echo "clock: selection is not exactly one alarm, stopping"; break; fi
  del=$(p observe | ref 'button "Delete"'); p tap "$del" > /dev/null
  echo "clock: deleted the 07:30 alarm"
done

# Calendar: events created by T5 after the baseline id.
"$ROOT/bench/calendar-check.sh" "${1:-1324}" --delete > /dev/null && echo "calendar: checked"

p stop
