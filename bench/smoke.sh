#!/usr/bin/env bash
# A quick end-to-end check of pua-android against a real phone, without any model: a minute and a half of scripted
# steps through the CLI, each with an expected result. Run it after changing the server or the screen format.
#
# It uses system apps and one public web page, and puts back what it changes (media volume, world clock order).
# The checks are written for a Galaxy with an English interface, with at least two cities in Clock's world clock.
# Usage: bench/smoke.sh
export ANDROID_SERIAL="${ANDROID_SERIAL:-$(adb devices -l | awk '/ usb:/{print $1; exit}')}"
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PUA="$ROOT/bin/pua-android"
[[ -x "$PUA" ]] || { echo "build the host first: make build (or go build -o bin/ ./cmd/pua-android)" >&2; exit 1; }
p() { "$PUA" "$@" 2>&1; }
ref() { grep -E "$1" | grep -oE "@e[0-9]+" | head -1; }

passed=0; failed=0
# check NAME TEXT PATTERN: passes when TEXT matches the extended regular expression PATTERN.
check() {
  if grep -qE -- "$3" <<< "$2"; then passed=$((passed + 1)); echo "ok    $1"
  else failed=$((failed + 1)); echo "FAIL  $1"; echo "      wanted: $3"; echo "      got:    $(head -c 300 <<< "$2" | tr '\n' ' ')"; fi
}
# The focused window of the owner's own screen (display 0), without the window's id.
focus() {
  adb shell dumpsys window displays 2>/dev/null | tr -d '\r' |
    awk '/mDisplayId=/ { own = ($0 ~ /mDisplayId=0( |$)/) } own && /mCurrentFocus=/ { sub(/.* u0 /, ""); sub(/}.*/, ""); print; exit }'
}
# The id of the task of package $1 on the owner's own screen, or nothing.
owner_task() {
  adb shell am stack list 2> /dev/null | tr -d '\r' |
    awk -v pkg="$1/" '/^RootTask id=/ { id = ($0 ~ /displayId=0 /) ? substr($2, 4) : "" } id != "" && index($0, pkg) { print id; exit }'
}
media() { adb shell cmd media_session volume --stream 3 --get 2>/dev/null | grep -oE 'volume is [0-9]+' | tr -d '\r'; }

# Touches are dropped on a locked phone, so a good half of these checks would fail for that reason alone.
if adb shell dumpsys window 2> /dev/null | grep -q 'isKeyguardShowing=true'; then
  echo "The phone is locked. Unlock it and run this again: the touch checks need it." >&2
  exit 2
fi

audio_restrictions() {
  for mode in ignore default deny foreground; do
    adb shell cmd appops query-op PLAY_AUDIO "$mode" | tr -d '\r' | sort | sed "s/^/$mode /" || return 1
  done
}
check_audio() {
  local actual
  if actual=$(audio_restrictions) && [[ "$actual" == "$audio_before" ]]; then
    check "$1" restored '^restored$'
  else
    check "$1" changed '^restored$'
  fi
}
# A session that still runs has apps muted, which is not how the owner had them.
p stop > /dev/null
audio_before=$(audio_restrictions) || { echo "Could not read the initial audio settings" >&2; exit 1; }
owner_before=$(focus)
media_before=$(media)
p rpc hello >/dev/null || { echo "Could not start PUA" >&2; exit 1; }
check_audio "starting PUA preserves existing audio settings"

# Two agents on one phone: the one that finishes first leaves the server and the agent screen to the other.
if [[ -d "$ROOT/bench/node_modules/@modelcontextprotocol" ]] && command -v node > /dev/null; then
  check "an agent that ends does not stop the server under another" "$(node "$ROOT/bench/two-clients.mjs" 2>&1)" '^kept$'
else
  echo "skip  two agents on one phone (run npm install in bench/ for the MCP client)"
fi

# Calculator: several steps in one call, tapped by label.
p open Calculator > /dev/null
out=$(p batch '[{"do":"tap","label":"C"},{"do":"tap","label":"2"},{"do":"tap","label":"+"},{"do":"tap","label":"3"},{"do":"tap","label":"="}]')
check "batch of taps by label" "$out" 'Ran 5 steps'
check "calculator shows the result" "$(p observe)" 'input "5 Calculation result"'
p tap C > /dev/null

# The owner's pause must not wait for a batch to finish: the step that is running ends, and the next one is refused.
p batch '[{"do":"wait","timeoutMs":3000},{"do":"tap","label":"7"}]' > "${TMPDIR:-/tmp}/pua-smoke-batch.$$" 2>&1 &
sleep 1
begun=$(date +%s)
p pause > /dev/null
check "pause answers while a batch is running" "$(( $(date +%s) - begun ))" '^[0-3]$'
wait
check "and the batch stops at its next step" "$(cat "${TMPDIR:-/tmp}/pua-smoke-batch.$$")" 'Stopped at step 2 of 2 \(tap\): the owner paused the agent'
rm -f "${TMPDIR:-/tmp}/pua-smoke-batch.$$"
check "the calculator did not get the paused tap" "$(p observe)" 'input "Calculator input field"'
p resume > /dev/null

# A ref belongs to the screen it was read from: one from the owner's screen is not acted on in a call for the agent's.
theirs=$(p observe --main | grep -E '^ *@e[0-9]+ text ' | grep -oE '@e[0-9]+' | head -1)
if [[ -n $theirs ]]; then
  check "a ref from the owner's screen is refused on the agent's" "$(p tap "$theirs")" "is on the owner's main screen"
else
  echo "skip  a ref from the owner's screen (no plain text element on it to try with)"
fi

# The owner opens the app the agent is in: Android moves it to their screen, and the agent is told so instead of
# reading it as its own. Only from the home screen, the one state of the owner's screen this check can put back,
# and only when they have no Calculator of their own open, which Android would bring up instead of moving ours.
calc=com.sec.android.app.popupcalculator
if [[ $owner_before == com.sec.android.app.launcher/* && -z $(owner_task "$calc") ]]; then
  five=$(p observe | ref 'button "5"')
  adb shell am start --display 0 -n "$calc/.Calculator" > /dev/null 2>&1
  sleep 2
  check "an app the owner opened is theirs, and the read says so" "$(p observe)" "$calc is on the owner's screen now"
  check "a ref from before it left is refused" "$(p tap "$five")" '^error: '
  adb shell input keyevent KEYCODE_HOME; sleep 1
  moved=$(owner_task "$calc"); [[ -n $moved ]] && adb shell am stack remove "$moved" > /dev/null 2>&1
  check "opened again, it starts on the agent screen" "$(p open Calculator)" 'agent screen: Calculator'
  check "and the owner's screen stays on home" "$(focus)" '^com\.sec\.android\.app\.launcher/'
else
  echo "skip  the owner opening the agent's app (their screen is not on home, or has a Calculator of its own)"
fi

# The batch runner leaves a phone alone that has locked or gone to sleep. The state is given, not made: locking the
# phone for a check would need its owner to unlock it again.
out=$(PHONE_STATE_FOR_TEST='mWakefulness=Asleep isKeyguardShowing=true' "$ROOT/bench/batch.sh" pua-android T1 2>&1)
check "a batch stops before its first task on a locked phone" "$out" '^stopped before T1: the phone is locked, asleep or not connected'

# Settings: a direct page, a label found by scrolling, back, and what is said about a page that does not exist.
# Settings' first page has several rows with "and" in their names: none of them may be picked for that word.
p open Settings > /dev/null
check "a batch can scroll the screen both ways without an element" "$(p batch '[{"do":"scroll_down"},{"do":"scroll_up"}]')" 'Ran 2 steps'
check "a label that several elements contain is not guessed" "$(p tap and)" 'nothing is labeled exactly "and", and [0-9]+ elements contain it'
check "nor is the one element that only contains it" "$(p tap Connected)" 'The only element containing it is "Connected devices" \(@e[0-9]+\)'
check "settings page opens directly" "$(p open settings:display)" 'agent screen: Display \(com.android.settings\)'
check "label found by scrolling" "$(p tap 'Font size and style' --scroll)" 'agent screen: Font size and style'
check "back" "$(p key back)" 'agent screen: Display'
# The page is at its top again after it is opened anew, and somewhere in its middle after a search that found something.
# A search that starts in the middle goes back up past its start, because the last screen down was a short one. The
# answer has to say where the page really is.
p stop > /dev/null; p open settings:display > /dev/null
before=$(p observe --coords | grep -oE '"[^"]+".*\([0-9]+,[0-9]+\)$')
missed=$(p tap 'zzz no such label' --scroll)
check "a search that scrolled and found nothing names what it passed" "$missed" 'was found, also after scrolling down to the end\. The screen is back where it started\. Further down it passed "'
check "and the screen is back where it started" "$([[ "$(p observe --coords | grep -oE '"[^"]+".*\([0-9]+,[0-9]+\)$')" == "$before" ]] && echo same)" '^same$'
p tap 'Font size and style' --scroll > /dev/null; p key back > /dev/null
before=$(p observe --coords | grep -oE '"[^"]+".*\([0-9]+,[0-9]+\)$')
missed=$(p tap 'zzz no such label' --scroll | grep -oE 'not quite where it started|back where it started' | head -1)
if [[ "$(p observe --coords | grep -oE '"[^"]+".*\([0-9]+,[0-9]+\)$')" == "$before" ]]; then where='back where it started'; else where='not quite where it started'; fi
check "from the middle of a page, it says where the page ended up" "$missed" "^$where\$"
check "several screens in one read" "$(p observe --more 1)" 'scrolled down \(1\).*|back where it started'
check "unknown settings page opens Settings" "$(p open settings:nosuchpage)" 'There is no direct page settings:nosuchpage'
check "unknown app names the problem" "$(p open zzz-no-such-app)" 'no installed app matches'

# A pause.
check "wait without text pauses" "$(p wait --timeout 400)" 'Paused for [0-9]+ ms'

# Slider: read, set by percent, set back, and compare with the phone's real media volume.
p open settings:sound > /dev/null
vol=$(p tap Volume --scroll)
slider=$(grep -A1 'text "Media"' <<< "$vol" | ref 'slider')
start=$(grep -A1 'text "Media"' <<< "$vol" | grep -oE 'value=[0-9]+' | cut -d= -f2)
check "slider shows its value" "$vol" 'slider "[0-9]+" value=[0-9]+ \(0 to [0-9]+\)'
# The volume is only ever turned down here, and put back: a check must not make the owner's phone louder.
if [[ -z "$slider" || -z "$start" ]]; then
  failed=$((failed + 1)); echo "FAIL  media slider not found"
elif [[ "$start" -eq 0 ]]; then
  echo "skip  setting the slider (media volume is 0, and this check never raises it)"
else
  check "slider set to a value" "$(p set-text "$slider" 0)" 'value=0 \(0 to [0-9]+\)'
  p set-text "$slider" "$start" > /dev/null
  check "media volume is back where it was" "$(media)" "^${media_before}\$"
fi

# Clock: a screen that never settles, typing into the focused field, a long press and a drag.
p open Clock > /dev/null
# A label that is both a heading and a button's text ("Lap") must go to the button, and a pause in a batch must
# count from the step before it: two laps of one second. (A running stopwatch takes 0.7 s to be read after a tap,
# so a shorter pause would already be over.)
p tap Stopwatch > /dev/null
laps=$(p batch '[{"do":"tap","label":"Start"},{"do":"wait","timeoutMs":1000},{"do":"tap","label":"Lap"},{"do":"wait","timeoutMs":1000},{"do":"tap","label":"Lap"},{"do":"tap","label":"Stop"}]')
check "a label goes to the button, not to a heading with the same word" "$laps" 'text "02"'
# The tap that starts a lap takes a few milliseconds to arrive, so a lap can read just under the second.
check "a pause in a batch counts from the step before it" "$laps" 'text "00:0(0\.9[5-9]|1\.0[0-9])"'
p tap Reset > /dev/null
p tap 'World clock' > /dev/null
p tap 'Add city' > /dev/null
out=$(p tap Search)
check "a ticking screen is read early" "$out" 'settled in [0-9]{1,3} ms|read after [0-9]+ ms'
field=$(p observe | ref 'input .*hint="Search"')
check "korean text goes into a field" "$(p set-text "$field" '런던')" 'input "런던"'
# Waiting for the words just typed must wait for the results, not stop at the field that holds them.
out=$(p batch '[{"do":"set_text","text":"London"},{"do":"wait","text":"London","timeoutMs":4000}]')
check "wait looks past the field that was typed into" "$out" 'London / UK'
p key back > /dev/null; p key back > /dev/null
list=$(p observe)
[[ "$list" == *'Add city'* ]] || { p key back > /dev/null; list=$(p observe); }
# A city's row reads: group "San Francisco | 17 hours behind | 03:14".
first=$(grep -oE 'group "[^"|]+ \| [^"]*(behind|ahead|Local time zone)' <<< "$list" | head -1 | cut -d'"' -f2 | sed 's/ |.*//')
if [[ -n "$first" ]]; then
  out=$(p long-press "$first")
  check "long press opens the selection with its Delete bar" "$out" 'button "Delete"'
  # The rows can differ in height, so the handles are looked up again before every drag.
  handles() { p observe --coords | grep -E 'drag to reorder' | grep -oE '\([0-9]+,[0-9]+\)$' | tr -d '()'; }
  order() { p observe | grep -oE 'button "[^,"]+, Double tap and hold' | cut -d'"' -f2 | cut -d, -f1 | head -2 | tr '\n' '>'; }
  second_above_first() {
    local h a b
    h=$(handles); a=$(sed -n 1p <<< "$h"); b=$(sed -n 2p <<< "$h")
    [[ -n "$a" && -n "$b" ]] || return 1
    p drag "${b%,*}" "${b#*,}" "${a%,*}" "$(( ${a#*,} - 100 ))" > /dev/null
  }
  if [[ $(handles | wc -l) -ge 2 ]]; then
    before=$(order)
    second_above_first
    check "drag moves a row" "$(order)" "^${before#*>}${before%%>*}>\$"
    # Put the owner's order back, and make sure of it: try again if a drag did not take.
    for attempt in 1 2 3; do
      [[ "$(order)" == "$before" ]] && break
      second_above_first
    done
    check "the order is back as it was" "$(order)" "^${before}\$"
  else
    echo "skip  drag (fewer than two cities in the world clock)"
  fi
  p tap Cancel > /dev/null
else
  echo "skip  long press and drag (no city in the world clock)"
fi

# The alarm editor: scrolling must reach what is below, and must never turn the time pickers on the way.
p tap Alarm > /dev/null
editor=$(p tap 'Add alarm')
time_before=$(grep -oE 'input "[0-9]+, (Hour|Minute)"' <<< "$editor" | tr '\n' ' ')
outer=$(ref 'scroll #nestedscrollview' <<< "$editor")
check "scrolling a container reaches what is inside it" "$(p scroll down "$outer")" 'Snooze'
p scroll down > /dev/null; p scroll down > /dev/null; p scroll up > /dev/null
check "scrolling leaves the time pickers alone" "$(p observe | grep -oE 'input "[0-9]+, (Hour|Minute)"' | tr '\n' ' ')" "^${time_before}\$"
p tap Cancel > /dev/null

# Use the regular browser for this page. Opening an HTTPS URL directly opens a Custom Tab
# whose shorter menu cannot exercise scrolling a menu over a scrollable page.
chrome=$(p open com.android.chrome)
address=$(ref 'input .*([Ss]earch|URL)' <<< "$chrome")
menu_before=; menu_after=; scrolled=
if [[ -n "$address" ]] && p tap "$address" > /dev/null &&
   address=$(p observe | ref 'input .*focused') &&
   p set-text "$address" 'https://en.wikipedia.org/wiki/Seoul#pua-menu-scroll' > /dev/null &&
   p key enter > /dev/null &&
   page=$(p wait 'Seoul - Wikipedia' --timeout 8000) && [[ "$page" == '"Seoul - Wikipedia" appeared '* ]] &&
   p tap 'Customize and control Google Chrome' > /dev/null; then
  menu_before=$(p observe)
  scrolled=$(p scroll down)
  menu_after=$(p observe)
  p key back > /dev/null
fi
check "a screen scroll moves the menu on top, not the page behind it" \
  "$(grep -c 'group "New tab"' <<< "$menu_before") $(grep -c '^Did scroll' <<< "$scrolled") $(grep -c 'app_menu_list' <<< "$menu_after") $(grep -c 'group "New tab"' <<< "$menu_after")" '^1 1 1 0$'

# A list that moves between two calls, here by a swipe that PUA knows nothing of: its views show other rows then. A
# ref of a row that left must not open the row that took its place.
rows=$(p open com.android.settings)
screen_id=$(p rpc hello | grep -oE '"agentDisplay": ?[0-9]+' | grep -oE '[0-9]+$')
row=$(ref '"Connections"' <<< "$rows")
for swipe in 1 2; do adb shell input -d "$screen_id" swipe 540 1800 540 500 300; sleep 0.7; done
moved=$(p tap "$row")
check "a ref of a row that left the screen does not open another row" "$moved" 'list has changed|no longer on screen'
check "and nothing was opened" "$moved" '# agent screen: Settings '
for swipe in 1 2 3; do adb shell input -d "$screen_id" swipe 540 600 540 1900 300; sleep 0.7; done
p observe > /dev/null
check "the row has its ref back when it is there again" "$(p tap "$row")" '# agent screen: Connections'
p key back > /dev/null

# Web: text joined into lines, a link followed by touch, back, scrolling.
web=$(p open 'https://en.wikipedia.org/wiki/Seoul')
check "web headings are named" "$web" 'heading "Seoul"'
check "web text carries its links inline" "$web" 'text ".*\{@e[0-9]+ capital\}'
check "web link is followed" "$(p tap capital; p wait 'Capital city' --timeout 5000)" 'Capital city'
check "back to the first page" "$(p key back; p wait 'Seoul - Wikipedia' --timeout 5000; p observe | head -1)" 'Seoul - Wikipedia'
check "web page scrolls" "$(p scroll down)" 'Did scroll'
# Scrolling up at the top must not drag the page down, which reloads it ("pull to refresh").
p scroll up > /dev/null
page_ref=$(p observe | ref ' web ')
p scroll up > /dev/null; p scroll up > /dev/null
check "scrolling up at the top does not reload the page" "$(p observe | ref ' web ')" "^${page_ref}\$"
# The keyboard's End key goes to the end of a long page in one step, where many scrolls would be needed.
p key page_end > /dev/null
check "a key goes to the end of a page at once" "$(p scroll down)" 'nothing moved'
p key page_top > /dev/null
check "and one goes back to its top" "$(p observe | ref ' web ')" "^${page_ref}\$"

# A page of our own, served from this computer: typing into a web form, a web button, and the owner's limits
# (a payment button and a password field must be refused, by element and by coordinates).
if command -v python3 > /dev/null; then
  port=8767
  (cd "$ROOT/bench" && exec python3 -m http.server "$port" --bind 127.0.0.1 > /dev/null 2>&1) &
  web_pid=$!
  trap 'kill "$web_pid" 2> /dev/null; adb reverse --remove "tcp:$port" > /dev/null 2>&1' EXIT
  adb reverse "tcp:$port" "tcp:$port" > /dev/null
  page=$(p open "http://localhost:$port/smoke-page.html")
  check "a page of our own opens with its content" "$page" 'heading "Smoke page"'
  check "web checkboxes come with the note about their state" "$page" 'does not report whether its checkboxes'
  name=$(grep -A1 'text "Name"' <<< "$page" | ref 'input'); [[ -n "$name" ]] || name=$(ref ' input$' <<< "$page")
  out=$(p set-text "$name" '홍길동')
  check "korean text goes into a web field" "$out" 'input "홍길동"'
  check "and it went in without the direct-set fallback" "$(grep -c 'Warning' <<< "$out")" '^0$'
  check "a web button's effect is in the same answer" "$(p tap 'Press me')" '~ .*[" ]pressed[" ]'
  check "a payment button is refused" "$(p tap '결제하기')" 'looks like a payment'
  at=$(p observe --coords | grep -E 'button "결제하기"' | grep -oE '\([0-9]+,[0-9]+\)$' | tr -d '()')
  check "and refused by coordinates too" "$(p tap-xy "${at%,*}" "${at#*,}")" 'looks like a payment'
  paid=$(p observe)
  check "nothing was paid" "$(grep -c 'PAID' <<< "$paid") $(grep -c 'not paid' <<< "$paid")" '^0 1$'
  check "a booking button is refused" "$(p tap '예매하기')" 'looks like a payment'
  check "nothing was booked" "$(p observe | grep -c 'BOOKED')" '^0$'
  # A drag between two elements of a page: the hold starts it, and the page gets the drop where the drag ends.
  boxes=$(p observe --coords)
  one=$(grep -E 'button "Box one"' <<< "$boxes" | grep -oE '\([0-9]+,[0-9]+\)$' | tr -d '()')
  two=$(grep -E 'button "Box two"' <<< "$boxes" | grep -oE '\([0-9]+,[0-9]+\)$' | tr -d '()')
  check "a drag on a web page is dropped where it ends" "$(p drag "${one%,*}" "${one#*,}" "${two%,*}" "${two#*,}")" 'dragged one onto two'
  # A list that redraws shows other rows in the same views. A ref goes with what it named, not with the view.
  beta=$(p observe | grep -oE '@e[0-9]+ Row beta' | grep -oE '@e[0-9]+')
  p tap 'Rotate rows' > /dev/null
  check "a ref stays with the row it named when rows trade places" "$(p tap "$beta")" 'hit Row beta'
  # Two rows with the same button: a label that names the row goes to that row, and one that fits neither is not
  # settled by taking the first.
  check "a joined label goes to the row that reads that way" "$(p tap 'Remove | Alice')" 'removed Alice'
  check "and is not guessed when no row reads that way" "$(p tap 'Remove | Carol')" 'rows start with "Remove"'
  # Both rows have a button that is called just that: neither is taken, and the answer says whose each one is.
  same=$(p tap 'Remove')
  check "one of two buttons with the same name is not guessed" "$same" '2 elements are labeled "Remove"'
  check "and the answer names their rows" "$(grep -c 'Alice' <<< "$same") $(grep -c 'Bob' <<< "$same") $(p observe | grep -c 'removed Alice')" '^1 1 1$'
  pw=$(p observe | ref 'password')
  check "a password field refuses text" "$(p set-text "$pw" 'hunter2')" 'password field'
  p tap "$pw" > /dev/null
  check "and a letter key pressed into it" "$(p key a)" 'password field'
  check "a number is a digit key, never a raw key code" "$(p key 26)" 'unknown key 26'
  # A page laid out for a computer: the browser waits after each tap to see whether a second one makes it a zoom.
  p open "http://localhost:$port/smoke-desktop.html" > /dev/null
  desk=$(p batch '[{"do":"tap","label":"Button 1"},{"do":"tap","label":"Button 2"},{"do":"tap","label":"Button 3"},{"do":"tap","label":"Button 4"},{"do":"tap","label":"Button 5"}]')
  check "five quick taps on a desktop page all arrive" "$(sed 's/(was.*//' <<< "$desk" | grep -oE 'hit [1-5]' | sort -u | wc -l | tr -d ' ')" '^5$'
  # A page that looks like a chat, with the browser checked as a messaging app for these calls. Its title row
  # says "Room One" and a notice under it says "Smoke Chat": only the title row tells which chat this is.
  limits=$(mktemp)
  chat=$(p open "http://localhost:$port/smoke-chat.html?t=$(date +%s)")  # never a cached copy
  echo '{"messagingApps":["com.android.chrome"],"allowSendIn":["Smoke Chat"]}' > "$limits"
  check "a chat name in a notice under the title does not unlock Send" "$(PUA_ANDROID_CONFIG=$limits p tap Send)" 'only allowed in chats the owner listed'
  check "nor Enter" "$(PUA_ANDROID_CONFIG=$limits p key enter)" 'only allowed in chats the owner listed'
  # With the browser's own bar at the top, that bar is the window's first row and no page can name the chat.
  if [[ $(grep -n '#toolbar' <<< "$chat" | cut -d: -f1) -gt $(grep -n 'Room One' <<< "$chat" | head -1 | cut -d: -f1) ]]; then
    echo '{"messagingApps":["com.android.chrome"],"allowSendIn":["Room One"]}' > "$limits"
    check "the name in the title row does" "$(PUA_ANDROID_CONFIG=$limits p tap Send)" 'sent 1'
  else
    echo "skip  Send in an allowed chat (the browser's bar is at the top of its window)"
  fi
  rm -f "$limits"
  kill "$web_pid" 2> /dev/null; wait "$web_pid" 2> /dev/null; adb reverse --remove "tcp:$port" > /dev/null 2>&1; trap - EXIT
else
  echo "skip  the page of our own (python3 is needed to serve it)"
fi

# The browser tab that was used goes away with its last page, so the owner does not find our test pages open.
for step in 1 2 3 4 5 6 7 8; do
  [[ "$(p key back)" == *'nothing on this screen'* ]] && break
done

# Leaving: nothing of ours is left on the phone, and the owner's screen shows what it showed.
check "stop releases the agent screen" "$(p stop)" 'Released the agent screen'
check_audio "stopping PUA restores the original audio settings"
check "no server process is left" "$(adb shell "ps -A -o ARGS | grep -c '^app_process / dev.pua.server'" | tr -d '\r')" '^0$'
# Killed, the server cannot put anything back itself. What started it does that within a moment: the apps have their
# sound again, and no window keeps the agent screen alive (Settings leaves an empty one).
p open settings:display > /dev/null; p open Calculator > /dev/null
adb shell 'kill -9 $(ps -A -o PID,ARGS | grep "app_process / dev.pua" | grep -v -e grep -e "sh -c" | awk "{print \$1}")'
sleep 4
check_audio "a killed server's apps get their sound back"
check "and nothing of its screen stays" "$(adb shell 'dumpsys SurfaceFlinger --list | grep -c pua-android; am stack list | grep "^RootTask id" | grep -vc "displayId=0"' | tr -d '\r' | tr '\n' ' ')" '^0 0 $'
check "the owner's screen kept its app" "$(focus)" "^$(sed 's/[][\\.*^$(){}+?|/]/\\&/g' <<< "$owner_before")\$"

echo
echo "$passed passed, $failed failed"
[[ $failed -eq 0 ]]
