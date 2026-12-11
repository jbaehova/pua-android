#!/usr/bin/env bash
# On a test phone with Chrome as default, put its test window in the background.
# Pass that window's taskId from adb shell am stack list. Start with PUA stopped.
set -eu -o pipefail
pua=${1:?usage: bash bench/smoke-chrome-menu.sh path/to/pua-android owner-task-id}
owner=${2:?pass the background Chrome task ID}
[[ "$owner" =~ ^[0-9]+$ ]]

owner_state() {
    adb shell am stack list | tr -d '\r' | awk -v task="taskId=$owner:" '
        /^RootTask id=/ { for (i=1; i<=NF; i++) if ($i ~ /^displayId=/) display=$i }
        $1 == task && $2 ~ /^com\.android\.chrome\// {
            for (i=1; i<=NF; i++) if ($i ~ /^visible=/) print display, $i
        }'
}
check_background() {
    [[ "$(owner_state)" == "displayId=0 visible=false" ]] || {
        echo "Expected the same Chrome task in the background on display 0." >&2; return 1;
    }
}
menu_ref() {
    "$pua" rpc observe '{"display":"agent"}' | node -e '
        const screen = JSON.parse(require("fs").readFileSync(0, "utf8"));
        const matches = screen.windows.filter(w => w.pkg === "com.android.chrome")
            .flatMap(w => w.nodes).filter(n => n.id === process.argv[1]);
        if (matches.length !== 1) throw Error("Expected one Chrome " + process.argv[1]);
        console.log("@e" + matches[0].ref);' "$1"
}
cleanup() {
    if [[ "$(owner_state)" == "displayId=0 "* ]]; then
        "$pua" stop >/dev/null
    else
        echo "Owner task missing from display 0. Restore it before stopping PUA." >&2
    fi
}
check_background
trap cleanup EXIT
"$pua" open https://example.com/ >/dev/null
check_background
menu=$(menu_ref menu_button)
"$pua" tap "$menu" >/dev/null
row=$(menu_ref open_in_browser_id)
if result=$("$pua" tap "$row" 2>&1); then
    echo "Chrome accepted the Custom Tab menu action." >&2; exit 1
fi
[[ "$result" == *"Open Chrome by name"* ]] || { echo "Missing browser recovery instruction." >&2; exit 1; }
check_background
"$pua" stop >/dev/null
trap - EXIT
check_background
echo "ok    Chrome owner task stayed in the background through the menu tap and stop"
