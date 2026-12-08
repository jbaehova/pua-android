# pua-android

**Phone Use Agent for Android.** Add one MCP server to Claude Code, Codex, Cursor or any other agent, and it can use your own Android phone, while you keep using it.

<p align="center"><img src="assets/demo.gif" width="460" alt="Left: the owner's screen with a stopwatch that keeps running. Right: the agent's hidden screen, where Claude Code works out a tip split in Calculator and then opens a Wikipedia page."></p>
<p align="center"><sub>A real Claude Code run. The stopwatch on the owner's screen keeps running, untouched, while the agent works on its hidden screen.</sub></p>

Tools that let an agent drive a phone already exist. pua-android is built to make it feel good on the phone you use every day: fast, cheap in tokens, and without taking the screen away from you. It is tuned first for Samsung Galaxy.

> **Status: early development.** Tested on a Galaxy S25 with One UI 9 and Android 17. Other phones should work from Android 11 on, and reports are welcome.

## What you do not need

- **No app on the phone.** A small server is started over adb under the shell user and exits when the agent is done. Nothing is installed.
- **No accessibility permission.** There is no accessibility service to enable, and the ones you already run keep running. Tools based on `uiautomator` switch them off while they read the screen.
- **No keyboard switch.** Korean and other languages are typed as they are, with your own keyboard left in place.
- **No Node or Python on the computer.** pua-android is one binary. The only other thing it needs is `adb`.
- **No giving up your screen.** Apps the agent opens run on a hidden background display, muted. You keep using the phone, and most things also work while it is locked. If the screen is off, pua-android turns it on at the lock screen for as long as the agent works and off again afterwards: nothing is unlocked, but you will see the screen light up.

## Install

**macOS and Linux**

```sh
curl -fsSL https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.sh | sh
```

**Windows** (PowerShell)

```powershell
irm https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.ps1 | iex
```

The scripts download the binary for your machine from the latest GitHub release, verify its SHA-256 checksum, and put it in `~/.local/bin` (macOS, Linux) or `%LOCALAPPDATA%\Programs\pua-android` (Windows, added to your PATH). Set `PUA_ANDROID_VERSION` to pin a release and `PUA_ANDROID_INSTALL_DIR` to choose the folder. You can also download a binary from the releases page yourself: it is a single file.

### The one prerequisite: adb

| System | Install adb |
| --- | --- |
| macOS | `brew install --cask android-platform-tools` |
| Windows | `winget install Google.PlatformTools` (Samsung phones also need the [Samsung USB driver](https://developer.samsung.com/android-usb-driver)) |
| Debian, Ubuntu | `sudo apt install adb` |
| Fedora | `sudo dnf install android-tools` |
| Arch | `sudo pacman -S android-tools` |

Or download [platform-tools](https://developer.android.com/tools/releases/platform-tools) from Google and put the folder on your PATH.

### On the phone

1. Turn on Developer options: Settings > About phone > Software information, tap **Build number** seven times.
2. Turn on **USB debugging** in Settings > Developer options.
3. On a Galaxy, turn off **Auto Blocker** (Settings > Security and privacy) if USB debugging is greyed out or commands are blocked.
4. Plug the phone in and tap **Allow** on the USB debugging prompt.

Android 11 or newer is required. Android 14 or newer keeps the background display from taking focus or the keyboard from your screen.

## Quick start

One command checks the phone and adds pua-android to Claude Code and Codex if they are installed:

```sh
pua-android setup
```

Or do the two steps yourself. `doctor` says what is wrong and how to fix it:

```sh
pua-android doctor
```

Add it to your agent. For Claude Code:

```sh
claude mcp add pua-android -- pua-android mcp
```

For any other agent that takes an MCP server config:

```json
{
  "mcpServers": {
    "pua-android": {
      "command": "pua-android",
      "args": ["mcp"]
    }
  }
}
```

Then ask the agent for something on your phone, for example "set an alarm for 7:30 on weekdays" or "find the transit route from Gangnam Station to Seoul Station in Naver Map".

Use it without the cable. With the phone on USB and on the same Wi-Fi as the computer, run this once:

```sh
pua-android wifi
```

It turns on wireless debugging, pairs by reading the pairing code from the phone's own dialog, and connects. Nothing to type. Later sessions reconnect over Wi-Fi by themselves. `pua-android wifi --off` undoes it.

### From a shell

The same operations are available as commands, which is handy for scripts and for trying things out:

```sh
pua-android open Calculator        # starts on the hidden agent screen
pua-android tap @e8                # by ref from the last screen
pua-android tap Save               # or by visible text
pua-android tap "About phone" --scroll   # scrolls down to find it
pua-android open "alarm:07:30?days=weekdays"   # shortcuts: alarm, timer:3m, event:?title=..&start=..
pua-android type @e12 "장보기 목록"
pua-android observe --main         # what you see on your own screen
pua-android stop                   # release the agent screen now
pua-android help                   # every command
```

## MCP tools

Nine tools, with short definitions, so they cost little context in every model call.

| Tool | What it does |
| --- | --- |
| `observe` | Read a screen as elements with refs such as `@e12`, optionally with a screenshot. With `more`, it also scrolls down and reads several screens in one call |
| `open` | Start an app by name or package, open a URL, or open a settings page such as `settings:display`. App links go straight to a result (`nmap://search?query=서울역`, `coupang://search?q=..`). Shortcuts set an alarm (`alarm:07:30?days=weekdays`), start a timer (`timer:3m`) or open a filled-in calendar event (`event:?title=..&start=2026-12-06T15:00`) in one step |
| `act` | Tap, long press, type, set text or scroll an element, by ref or by its visible text. With `scroll`, it scrolls down to find an element that is not on screen yet. On a slider, set text sets its value (`50%`) |
| `press` | Press a key such as back or enter |
| `gesture` | Tap, long press, double tap, swipe, drag, scroll or pinch, by coordinates or from one element to another, when no plain action fits. Drag reorders rows |
| `wait` | Wait until text appears or disappears, or pause for a set time |
| `batch` | Run up to 30 steps in order in one call, then answer once |
| `handoff` | Move the agent screen's app to your own screen, for a step only you can do (login, payment, a one-time code) |
| `apps` | List installed apps |

Every action waits for the screen to settle and answers with only what changed, so the agent rarely needs a separate read. A screen that never settles, such as a running stopwatch, is read after a moment instead of waited out. App names are forgiving: "Google Calendar", "알람" and "카톡" all work, and a miss answers with the closest matches.

Web pages are read as text. A paragraph is one line with its links marked inline (`{@e41 capital}`), and short items in a row, such as a menu or a table row, share a line. An article or a search result page costs about half the tokens it would as one line per element. A long page is listed from what is in view, up to about 12,000 characters, with a count of what is above and below: scrolling moves on from there.

## You stay in control

- `pua-android pause` stops the agent from acting at once. It can still read screens. `pua-android resume` lets it continue.
- When a step needs you, the agent calls `handoff`: the app moves from its hidden screen to yours. When you are done, the agent opens the app again and continues in the same place.
- `pua-android stop` ends the session and removes the hidden screen.

## Limits you set

The limits are enforced by the phone-side server on every tap, text entry and app launch. The agent has no tool to change them.

- **Banking, payment, wallet, password and authenticator apps are blocked.** The agent cannot open them, and their screens show no content.
- **Payment, order, booking and transfer buttons need you.** Buying, booking a ticket or a room, calling a taxi: the agent is told to ask you. This also holds for taps by coordinates.
- **Messages go only to chats you allow.** Send buttons and Enter in messaging apps work only in chats you list.
- **Password fields refuse text**, and one-time codes are masked when the screen is read.

They are read from a config file on the computer: `~/.config/pua-android/config.json` on macOS and Linux, `%AppData%\pua-android\config.json` on Windows, or the path in `PUA_ANDROID_CONFIG`.

```json
{
  "allowSendIn": ["My Chatroom"],
  "allowApps": [],
  "blockApps": ["com.example.app"],
  "allowRisky": false
}
```

| Key | Meaning |
| --- | --- |
| `allowSendIn` | Chat titles where the agent may send messages. Empty by default, so it can send nowhere |
| `allowApps` | Packages to take off the built-in blocked list |
| `blockApps` | More packages to block |
| `allowRisky` | `true` lets the agent tap payment, order and transfer buttons. Leave it `false` unless you mean it |

`pua-android doctor` shows the limits in effect.

## Benchmark

Six everyday tasks in system apps (alarm, timer, dark mode, a note with Korean text, a calendar event, a calculation), each done by Claude Code in headless mode with Opus at high effort, with only the tool's MCP server attached. Same phone, same prompts.

| Six tasks, total | mobile-mcp 1.0.21 | agent-device 0.21.46 | pua-android |
| --- | --- | --- | --- |
| Wall time | 230 s | 224 s | 73 to 80 s |
| Model calls | 58 | 83 | 24 to 26 |
| Input tokens | 1.82M | 5.07M | 0.21M to 0.23M |
| Runs that took over the owner's screen | 6 of 6 | 6 of 6 | 0 of 18 |

Method: measured in December 2026 on a Galaxy S25 (One UI 9, Android 17), with Claude Code in headless mode on Opus at high effort as the agent and the same six tasks for every tool. The other tools (mobile-mcp 1.0.21, agent-device 0.21.46) were run once per task. pua-android v0.1.4 was run for three rounds, and the ranges are the three round totals; all 18 runs succeeded. In the second round the alarm task started with the first round's alarm still on the phone, which cost it three extra calls. Much of the gap comes from doing less per task: actions answer with only what changed, several steps go in one call, and alarms, timers and calendar events open already filled in. Tasks, harness and run summaries are in [`bench/`](bench/).

A wider set, 176 tasks now, covers settings, clocks, notes, sliders, reordering by drag, date and time pickers, web pages and web forms, frames and tabs, pages that grow as they are scrolled, PDFs, maps, shopping, video, documents, contacts, tasks that carry something from one app to another, and a message to the owner's own chat. One round of the 156 tasks it had at v0.1.28: 153 done, in 3,036 s (19 s per task), 913 model calls (5.9 per task), 65 screenshots and 10.7M input tokens. The other three stopped where they had to: an app that closes itself while debugging is on, a store that first wants the owner to agree to a privacy notice, and a login, which pua-android leaves to the owner because it does not type passwords. Nine tool calls failed on the way (a ref gone stale after a page change, a label that was not there) and the agent recovered from each. The six tasks above took 70 s and 23 model calls in that round. The 140 tasks that were also in the round at v0.1.24 went from 2,805 s and 71 screenshots to 2,684 s and 57.

Each batch of new tasks is run, read and fixed before the next. The ten added after that round showed three things, fixed in v0.1.30: one text of several paragraphs was listed as its first 500 characters with no way to read the rest, a ref moved to another row when a list redrew its rows in other views, and nothing told the agent that it had reached the end of a long page. The task on a page that grows as it is scrolled went from 127 s, 24 model calls and 13 screenshots to 23 s, 4 calls and none, and the one that needs the end of a long page from 51 s and 11 calls to 13 s and 5. Twelve reading and list tasks run again after the fixes went from 219 s and 64 calls to 186 s and 57.

These are small samples on one phone. Run the harness on yours and open an issue with what you see. `bench/smoke.sh` checks an install against a phone in a minute and a half, without a model.

## Limits

- Some banking and payment apps refuse to start while USB or wireless debugging is on. This applies to every adb-based tool, and `doctor` lists the ones it knows about.
- Only one tool can use UI automation on a phone at a time. Stop other phone tools first (`uiautomator`, mobile-mcp, agent-device, Appium). `doctor` finds them.
- A locked phone takes no touches, so gestures by coordinates and drags are refused there, buttons in web pages may not react (Chrome only reacts to a real touch), and a long press goes in a way some apps handle differently. Text that has no keys (Korean, emoji) cannot be typed into apps that only accept pasted text, because Android blocks the clipboard on a locked phone. Actions on elements of apps, links in web pages (opened by their address) and ASCII text work. pua-android tells the agent when a step could not be done or may not have taken. On the test phone, 8 of 9 tasks passed with the phone asleep and locked; the ninth needed Korean text.
- While the agent works on a locked phone, the lock screen is lit, and on the test phone the PIN prompt came up now and then. Why is not understood yet. Unlock the phone if that bothers you.
- Web pages do not say whether their checkboxes and radio buttons are on, and often not what they are called: Chrome only reports that to a screen reader. pua-android tells the agent, which then looks at a screenshot.
- An app is muted while the agent has it open, and gets its sound back when you start using it on your own screen or when the session ends. Versions up to v0.1.22 gave the sound back in a way the phone did not honor, so apps the agent had opened stayed silent, also after a restart of the phone. If that happened to you, update and run `pua-android stop` once: it gives every app its sound back.
- When you open an app the agent is working in (by its icon, or by a link in another app), the phone moves that app to your screen. The agent is told that you have it, and its taps on that app are refused. It can take the app back by opening it again, which it is told to do only when the task cannot go on without it. Versions up to v0.1.28 went on listing the app as if it were still on the agent screen.
- In a drag on a web page, Chrome on Android hands over plain text only. A page that passes anything else with the drag (HTML, for one) gets its drop with that part empty. Seen with the tool's own drags, not compared with a finger.
- Sliders in web pages cannot be set by value, only by a tap at the right point: the browser does not report their range. Opening and closing hours and result cards in Google Maps, among others, carry no text for tools and are read from screenshots.
- What the agent searches for goes into your own app histories.
- Screens without an accessibility tree (maps, games, some web views) are read from screenshots, which costs more tokens.
- Tested on one phone so far. Reports from other models and Android versions are welcome.

## Build from source

You need Go (the version in `go.mod`).

```sh
git clone https://github.com/jbaehova/pua-android.git
cd pua-android
make build        # or: go build -o bin/ ./cmd/pua-android
bin/pua-android doctor
```

The phone-side server is a small Java program, committed as a built jar at `internal/phone/pua-server.jar` and embedded in the binary, so building the host needs only Go. To change the server, edit `server/` and run `make server`, which needs a JDK and the Android SDK (build-tools 36.0.0 and platform android-36), then `make build` again.

`make test` runs `go vet` and the tests.

## How it works

```
Agent (Claude Code, Codex, Cursor, ...)
   |  MCP over stdio, or the CLI
pua-android on the computer        one Go binary
   |  one socket through adb (USB or Wi-Fi)
Server on the phone                pushed with adb, runs as the shell user, no APK
   |- reads the UI tree of every display
   |- creates the hidden agent display and captures it
   |- acts through accessibility actions, input events and the clipboard
```

The model is your agent's own. pua-android has no model and no API key: it is the agent's eyes and hands on the phone.

## Contributing

Reports from other phones are especially welcome: open a device report issue, also when everything works. See [CONTRIBUTING.md](CONTRIBUTING.md) for building and testing, and [SECURITY.md](SECURITY.md) for reporting a way around the limits.

## License

[Apache-2.0](LICENSE)
