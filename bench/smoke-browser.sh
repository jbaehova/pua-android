#!/usr/bin/env bash
# With the default browser open on the owner's screen, run this once for Chrome
# and once for Samsung Internet. Pass the path to the newly built CLI.
set -eu -o pipefail
pua=${1:?"usage: bash bench/smoke-browser.sh path/to/pua-android"}
url=https://example.com/
handler=$(adb shell cmd package resolve-activity --brief -a android.intent.action.VIEW -d "$url" | tr -d '\r' | tail -1)
browser=${handler%%/*}
case "$browser" in com.android.chrome|com.sec.android.app.sbrowser) ;; *) echo "Select Chrome or Samsung Internet as the default browser first." >&2; exit 1 ;; esac

# Include the display so that moving the very same task also fails this check.
visible_task() {
    adb shell am stack list | tr -d '\r' | awk -v pkg="$browser/" -v side="$1" '
        /^RootTask id=/ { split($2, a, "="); root=a[2]; main=($0 ~ /displayId=0( |$)/) }
        !found && ((side=="owner") == main) && index($0, pkg) && / visible=true( |$)/ { found=root }
        END { if (found) print found }'
}
owner=$(visible_task owner)
[[ -n "$owner" ]] || { echo "Bring the default browser to the foreground before starting." >&2; exit 1; }

open_and_check() {
    "$pua" open "$1" >/dev/null
    [[ "$(visible_task owner)" == "$owner" ]] || { echo "Owner browser task moved on open." >&2; return 1; }
    current=$(visible_task agent)
    [[ -n "$current" && "$current" != "$owner" ]] || { echo "Missing separate agent browser task." >&2; return 1; }
}
stop_and_check() {
    "$pua" stop >/dev/null
    [[ "$(visible_task owner)" == "$owner" ]] || { echo "Owner browser task disappeared on stop." >&2; return 1; }
}
trap '"$pua" stop >/dev/null' EXIT
open_and_check "$url"
stop_and_check
open_and_check "$browser"
agent=$current
open_and_check "$url"
[[ "$current" == "$agent" ]] || { echo "Direct URL did not reuse the agent window." >&2; exit 1; }
stop_and_check
trap - EXIT
echo "ok    $browser kept the owner's foreground task through both URL launch paths and shutdown"
