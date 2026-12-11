#!/usr/bin/env bash
# With the default browser open on the owner's screen, run this once for Chrome
# and once for Samsung Internet. For Chrome, open a unique synthetic owner
# page first and pass its exact URL. The page check requires Node 22+.
set -eu -o pipefail
pua=${1:?"usage: bash bench/smoke-browser.sh path/to/pua-android [owner-page-url]"}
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

port=
cleanup() {
    "$pua" stop >/dev/null
    if [[ -n "$port" ]]; then adb forward --remove "tcp:$port" >/dev/null; fi
}
if [[ "$browser" == com.android.chrome ]]; then
    owner_url=${2:?"pass the exact URL of the owner's synthetic Chrome page"}
    [[ "$owner_url" != "$url" ]] || { echo "Choose a different owner URL." >&2; exit 1; }
    port=$(adb forward tcp:0 localabstract:chrome_devtools_remote | tr -d '\r')
fi
trap cleanup EXIT
owner_page_visible() {
    [[ -n "$port" ]] || return 0
    # Inspect only the exact synthetic page, without activating it.
    node --input-type=module - "$port" "$owner_url" <<'JS'
const [port, url] = process.argv.slice(2);
const timeout = setTimeout(() => process.exit(1), 5000);
const pages = await (await fetch('http://127.0.0.1:' + port + '/json/list')).json();
const matches = pages.filter(page => page.type === 'page' && page.url === url);
if (matches.length !== 1) throw Error('Expected one matching owner test page.');
const socket = new WebSocket(matches[0].webSocketDebuggerUrl);
socket.onopen = () => socket.send(JSON.stringify({
    id: 1, method: 'Runtime.evaluate', params: {expression: 'document.visibilityState'}
}));
socket.onmessage = ({data}) => {
    const reply = JSON.parse(data);
    if (reply.id !== 1) return;
    clearTimeout(timeout);
    socket.close();
    if (reply.result?.result?.value !== 'visible') {
        console.error('Chrome owner test page is hidden.');
        process.exitCode = 1;
    }
};
JS
}
owner_page_visible
open_and_check() {
    "$pua" open "$1" >/dev/null
    [[ "$(visible_task owner)" == "$owner" ]] || { echo "Owner browser task moved on open." >&2; return 1; }
    current=$(visible_task agent)
    [[ -n "$current" && "$current" != "$owner" ]] || { echo "Missing separate agent browser task." >&2; return 1; }
    owner_page_visible
}
stop_and_check() {
    "$pua" stop >/dev/null
    [[ "$(visible_task owner)" == "$owner" ]] || { echo "Owner browser task disappeared on stop." >&2; return 1; }
    owner_page_visible
}
open_and_check "$url"
stop_and_check
open_and_check "$browser"
agent=$current
open_and_check "$url"
if [[ "$browser" == com.sec.android.app.sbrowser && "$current" != "$agent" ]]; then
    echo "Direct URL did not reuse the Samsung Internet agent window." >&2; exit 1
fi
stop_and_check
if [[ -n "$port" ]]; then adb forward --remove "tcp:$port"; fi
trap - EXIT
echo "ok    $browser kept the owner's foreground task through both URL launch paths and shutdown"
