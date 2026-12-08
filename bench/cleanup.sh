#!/usr/bin/env bash
# Removes what the baseline tasks leave on the phone, using pua-android's own CLI on the agent screen:
# the "장보기 목록" and "쿠팡 메모" Keep notes (also from Trash), the 07:30 weekday alarm, and "pua 테스트"
# calendar events, "pua 테스트 문서" documents in Google Docs, "pua 테스트 시트" spreadsheets in Google Sheets and
# the "pua 테스트 연락처" contact (all also from their Trash), and the Chrome tabs that tasks left open. The
# KakaoTalk test message from T10 is not removed here.
# It only touches items with those exact names. It never empties Keep's whole Trash.
# Usage: bench/cleanup.sh [calendar-baseline-id]
# Several transports (USB and Wi-Fi) make plain adb calls ambiguous: pin one phone, preferring USB.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PUA="$ROOT/bin/pua-android"
[[ -x "$PUA" ]] || { echo "build the host first: make build (or go build -o bin/ ./cmd/pua-android)" >&2; exit 1; }
p() { "$PUA" "$@"; }

# Only one program can use UI automation on a phone at a time, and the other tools leave theirs running after a
# run: mobile-mcp's helper stays on the phone for half an hour, and both keep a background process on this
# computer. With them there, nothing below could connect, and a test alarm stayed on the phone once.
adb shell 'pkill -f com.mobilenext.mobilecli.DeviceServer' > /dev/null 2>&1
pkill -f 'mobilecli-[a-z0-9-]* daemon' > /dev/null 2>&1
pkill -f 'node_modules/agent-device/dist' > /dev/null 2>&1
ref() { grep -E "$1" | grep -oE "@e[0-9]+" | head -1; }

# Keep: delete every note the tasks create ("장보기 목록" lists, "쿠팡 메모" text notes), then delete each one
# forever from Trash.
KEEP_NOTES='group "(List|Text) note\. (장보기 목록|쿠팡 메모|pua 임시 메모)'
for round in 1 2 3 4; do
  n=$(p open "Google Keep" | ref "$KEEP_NOTES")
  [[ -z "$n" ]] && break
  p long-press "$n" > /dev/null
  m=$(p observe | ref 'More options'); d=$(p tap "$m" | ref '"Delete"'); c=$(p tap "$d" | ref 'button "Delete"')
  p tap "$c" > /dev/null
  echo "keep: moved a note to Trash"
done
drawer=$(p observe | ref 'Open navigation drawer'); p tap "$drawer" > /dev/null
t=$(p observe | ref '"Trash"'); p tap "$t" > /dev/null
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
  if [[ "$(p observe | grep -c '"1 selected"')" != "1" ]]; then echo "clock: selection is not exactly one alarm, stopping"; break; fi
  del=$(p observe | ref 'button "Delete"'); p tap "$del" > /dev/null
  echo "clock: deleted the 07:30 alarm"
done

# Docs and Sheets: "pua 테스트 문서" documents and "pua 테스트 시트" spreadsheets, out of the list and then out of
# Trash for good. Both apps have the same list, menu and Trash.
drive_file() { # <app> <file name> <word for the messages>
  p open "$1" > /dev/null
  for round in 1 2 3; do
    m=$(p observe | ref "group \"More actions for $2")
    [[ -z "$m" ]] && break
    p tap "$m" > /dev/null
    p batch '[{"do":"tap","label":"Move to trash","scroll":true}]' > /dev/null
    c=$(p observe | ref 'button "Move to trash"'); [[ -n "$c" ]] && p tap "$c" > /dev/null
    echo "$3: moved a file to Trash"
  done
  d=$(p observe | ref 'Open navigation drawer'); t=$(p tap "$d" | ref 'checkitem "Trash"')
  if [[ -n "$t" ]]; then
    p tap "$t" > /dev/null; sleep 1
    for round in 1 2 3; do
      m=$(p observe | ref "group \"More actions for $2")
      [[ -z "$m" ]] && break
      f=$(p tap "$m" | ref '"Delete forever"'); c=$(p tap "$f" | ref 'button "Delete forever"')
      [[ -n "$c" ]] && p tap "$c" > /dev/null
      sleep 1
      echo "$3: deleted a file forever"
    done
  fi
}
drive_file "Google Docs" "pua 테스트 문서" docs
drive_file "Google Sheets" "pua 테스트 시트" sheets

# Contacts: the "pua 테스트 연락처" contact, out of the list and then out of Trash. Only ever one at a time, and
# only when the selection is exactly that one contact.
contact_selected() { [[ "$(p observe | grep -c '"1 selected"')" == "1" && "$(p observe | grep -c 'desc="Checked, Check box,pua 테스트 연락처"')" == "1" ]]; }
p open Contacts > /dev/null
for round in 1 2; do
  s=$(p observe | ref 'button "Search"'); p tap "$s" > /dev/null; p type "pua 테스트 연락처" > /dev/null 2>&1
  # The search field holds the same words: only a result row counts.
  n=$(p observe | grep -v ' input ' | ref '"pua 테스트 연락처"')
  [[ -z "$n" ]] && { p key back > /dev/null; p key back > /dev/null; break; }
  p tap "$n" > /dev/null
  m=$(p observe | ref '"More"'); [[ -z "$m" ]] && break
  d=$(p tap "$m" | ref 'group "Delete"'); [[ -z "$d" ]] && break
  c=$(p tap "$d" | ref 'button "Move to Trash"'); [[ -z "$c" ]] && break
  p tap "$c" > /dev/null
  echo "contacts: moved the test contact to Trash"
  p open Contacts > /dev/null
done
p open Contacts > /dev/null
m=$(p observe | ref 'image "More options"'); t=$(p tap "$m" | ref 'group "Trash"')
if [[ -n "$t" ]]; then
  p tap "$t" > /dev/null
  for round in 1 2 3; do
    n=$(p observe | ref 'group "pua 테스트 연락처 \|')
    [[ -z "$n" ]] && break
    p long-press "$n" > /dev/null
    if ! contact_selected; then echo "contacts: selection is not exactly the test contact, stopping"; break; fi
    del=$(p observe | ref 'button "Delete"'); p tap "$del" > /dev/null
    if [[ "$(p observe | grep -c '"Permanently delete 1 contact?"')" != "1" ]]; then echo "contacts: unexpected dialog, stopping"; break; fi
    c=$(p observe | grep -A3 'Permanently delete 1 contact' | ref 'button "Delete"'); p tap "$c" > /dev/null
    sleep 1
    echo "contacts: deleted the test contact forever"
  done
fi

# Calendar: events created by T5 after the baseline id.
"$ROOT/bench/calendar-check.sh" "${1:-1324}" --delete > /dev/null && echo "calendar: checked"

# Chrome: the tabs that tasks left open. Only tabs that can be tied to a task are closed (see the script).
p open Chrome > /dev/null && python3 "$ROOT/bench/close-test-tabs.py"

p stop
