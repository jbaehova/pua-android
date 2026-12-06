#!/usr/bin/env bash
# Lists calendar events created after the baseline id, and deletes the ones the T5 task creates.
# A delete through the provider only marks the event; the calendar app keeps showing it until the deletion
# syncs, and a following T5 run would then find it. So after deleting, wait until the row is gone.
# Usage: calendar-check.sh <baseline-max-id> [--delete]
# Several transports (USB and Wi-Fi) make plain adb calls ambiguous: pin one phone, preferring USB.
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
set -uo pipefail
BASE=$1
adb shell "content query --uri content://com.android.calendar/events --projection _id:title:dtstart:dtend:eventLocation:deleted --where '_id>$BASE'" || true
if [[ "${2:-}" == "--delete" ]]; then
  for id in $(adb shell "content query --uri content://com.android.calendar/events --projection _id:title:deleted --where '_id>$BASE'" | grep 'title=pua 테스트' | grep 'deleted=0' | grep -oE '_id=[0-9]+' | cut -d= -f2); do
    adb shell "content delete --uri content://com.android.calendar/events/$id" && echo "deleted event $id"
  done
  for i in $(seq 1 60); do
    left=$(adb shell "content query --uri content://com.android.calendar/events --projection _id --where \"_id>$BASE AND title='pua 테스트'\"" | grep -c '_id=')
    [[ "$left" == "0" ]] && { echo "deletion synced"; exit 0; }
    sleep 2
  done
  echo "deletion not synced after 120 s"
fi
