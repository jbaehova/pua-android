# pua-android

**Phone Use Agent for Android.** Your coding agent uses the apps on your own Android phone, on a screen you do not see, while you keep using the phone.

<p align="center"><img src="assets/demo.gif" width="460" alt="Left: the owner's screen with a stopwatch that keeps running. Right: the agent's hidden screen, where Claude Code works out a tip split in Calculator and then opens a Wikipedia page."></p>
<p align="center"><sub>A real Claude Code run. The stopwatch on the owner's screen keeps running, untouched, while the agent works on its hidden screen.</sub></p>

Your phone already has what an agent lacks: your apps, signed in. pua-android connects Claude Code, Codex, Cursor or any other agent that speaks MCP to that phone. The agent works on a hidden second display, so it does not take your screen, your keyboard or your sound. When a step is yours (a login, a payment, a one-time code), it hands the app over to your screen, and goes on from the same place when you are done.

It is built for the phone you use every day, and measured on one. On six everyday tasks it took about a third of the time and an eighth or less of the input tokens of the two other phone tools measured, and it was the only one that left the owner's screen alone. The numbers, and what they do not show, are under [Benchmark](#benchmark).

> **Status: early development.** Tested on one phone: a Galaxy S25 with One UI 9 and Android 17. It needs Android 11, and Android 14 or newer keeps the hidden display from taking focus or the keyboard from your screen. Reports from other phones are welcome, also when everything works.

## Before you connect your phone

Know what you are handing over. pua-android has no model and no account of its own: it is your agent's eyes and hands on the phone.

- **What the agent reads goes to your agent.** Screen text, and screenshots when the agent asks for one, are sent to your MCP client, which sends them to its model provider like anything else in the conversation. That includes your own screen when the agent reads it, which it is told to do only for what you ask about.
- **The limits are a seat belt, not a wall.** Banking, payment and password apps are blocked by package name, and payment buttons, password fields and sending in chats are caught by what they say on screen ([Limits you set](#limits-you-set)). An app that is not on the list, or a button with an unusual label, is not caught. Connect a phone and accounts you would let the agent see.
- **The limits bind the phone tools, not your computer.** An agent that also has a shell on your computer can run `adb` itself or edit the config file. Give such an agent only the access you would give a person at your keyboard.
- **USB debugging has to be on** while you use it, and some banking and payment apps refuse to start while it is. Turn it off when you do not use pua-android.

## What you do not need

- **No app on the phone.** There is no APK to install. The computer pushes a small helper over adb, which runs under the shell user and exits when the session ends or after a minute without one.
- **No accessibility permission.** There is no accessibility service to enable, and the ones you already run keep running. Tools based on `uiautomator` switch them off while they read the screen.
- **No keyboard switch.** Korean and other languages are typed as they are, with your own keyboard left in place.
- **No Node or Python on the computer.** pua-android is one binary. The only other thing it needs is `adb`.
- **No giving up your screen.** Apps the agent opens run on a hidden background display, muted. You keep using the phone, and most things also work while it is locked. A few apps refuse a second display and come up on yours: the agent is told when that happens. If the screen is off, pua-android turns it on at the lock screen for as long as the agent works and off again afterwards: nothing is unlocked, but you will see the screen light up.

## Install

**macOS and Linux**

```sh
curl -fsSL https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.sh | sh
```

**Windows** (PowerShell)

```powershell
irm https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.ps1 | iex
```

The scripts download the binary for your machine from the latest GitHub release, verify its SHA-256 checksum, and put it in `~/.local/bin` (macOS, Linux) or `%LOCALAPPDATA%\Programs\pua-android` (Windows, added to your PATH). Set `PUA_ANDROID_VERSION` to pin a release and `PUA_ANDROID_INSTALL_DIR` to choose the folder. 

Rather not pipe a script into a shell? Download the file for your system from the [releases page](https://github.com/jbaehova/pua-android/releases) (`pua-android-darwin-arm64`, `-darwin-amd64`, `-linux-amd64`, `-linux-arm64`, `-windows-amd64.exe`, `-windows-arm64.exe`), compare it with `checksums.txt` (`shasum -a 256 <file>`, or `Get-FileHash <file>` in PowerShell), make it executable and put it on your PATH as `pua-android`. It is a single file. Go users can run `go install github.com/jbaehova/pua-android/cmd/pua-android@latest`.

If the shell does not find `pua-android` afterwards, the folder is not on your PATH yet: open a new terminal, or run it by its full path (`~/.local/bin/pua-android doctor`). On Windows, `Get-Command pua-android` shows which copy runs, and an agent that is running holds the file open, so close it before you upgrade.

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

On Linux, a phone that shows as `no permissions` needs a udev rule and your user in the `plugdev` group: `pua-android doctor` prints the lines. `unauthorized` means the prompt on the phone was not answered, so unlock the phone and look for it.

pua-android also finds adb outside your PATH (the `ADB` variable, an Android SDK, the usual install folders), so run `pua-android doctor` before you install another copy.

## Try it

One command checks the phone and adds pua-android to Claude Code and Codex when they are installed. `pua-android setup --print` only shows what it would do.

```sh
pua-android setup
```

Then ask your agent:

> Open the calculator on my phone and work out 12 times 34.

The answer is 408, and your screen did not change while it was worked out: the calculator ran on the hidden display. `pua-android observe` shows what is on that display, and `pua-android stop` ends the session and removes it.

Something not working? `pua-android doctor` checks adb, the phone and the setup, and says how to fix what it finds.

### Add it to an agent yourself

```sh
claude mcp add --scope user pua-android -- pua-android mcp     # Claude Code
codex mcp add pua-android -- pua-android mcp                   # Codex
```

For Cursor and any other agent that takes an MCP server config:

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

An agent started from a desktop icon may not have your shell's PATH: give it the full path of the binary then. With several phones connected, pick one with `pua-android --serial ID mcp` or the `ANDROID_SERIAL` variable.

### Approvals

Agents ask you before a tool acts, and that is a good default for a phone. The three tools that only look (`observe`, `wait`, `apps`) say so, and Codex runs those without asking. To let an agent act without a yes each time:

- **Claude Code**: choose "always allow" at the first prompt, or start it with `--allowedTools mcp__pua-android`.
- **Codex**: add `default_tools_approval_mode = "approve"` under `[mcp_servers.pua-android]` in `~/.codex/config.toml`. `codex exec` has nobody to ask, so there it needs this line.

The [limits you set](#limits-you-set) hold either way: they are enforced on the phone, not by the agent's prompts.

## Daily use

- **Hand over and take back.** When a step needs you, the agent calls `handoff`: the app moves from its hidden screen to yours. When you are done, the agent opens the app again and continues in the same place.
- **Open the same app yourself.** When you open an app the agent is working in, the phone moves it to your screen. The agent is told that you have it, and its taps on that app are refused.
- **Pause.** `pua-android pause` stops the agent from acting: a step that is running finishes, and nothing after it starts. It can still read screens. `pua-android resume` lets it continue.
- **Stop.** `pua-android stop` ends the session, removes the hidden screen and gives every app the agent opened its sound back.
- **Without the cable.** With the phone on USB and on the same Wi-Fi as the computer, run this once:

```sh
pua-android wifi
```

It turns on wireless debugging, pairs by reading the pairing code from the phone's own dialog, and connects. Nothing to type. Later sessions reconnect over Wi-Fi by themselves. Pairing reads the code from the phone's Settings, which works with the phone set to English or Korean. Wireless debugging stays on until you run `pua-android wifi --off`.

## From a shell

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

## Benchmark

Six everyday tasks in system apps (alarm, timer, dark mode, a note with Korean text, a calendar event, a calculation), each done by Claude Code in headless mode with Opus at high effort, with only the tool's MCP server attached. Same phone, same prompts.

| Six tasks, total | mobile-mcp 1.0.21 | agent-device 0.21.46 | pua-android |
| --- | --- | --- | --- |
| Wall time | 230 s | 224 s | 73 to 80 s |
| Model calls | 58 | 83 | 24 to 26 |
| Input tokens | 1.82M | 5.07M | 0.21M to 0.23M |
| Runs that took over the owner's screen | 6 of 6 | 6 of 6 | 0 of 18 |

Method: measured in December 2026 on a Galaxy S25 (One UI 9, Android 17), with Claude Code in headless mode on Opus at high effort as the agent and the same six tasks for every tool. The other tools (mobile-mcp 1.0.21, agent-device 0.21.46) were run once per task. pua-android v0.1.4 was run for three rounds, and the ranges are the three round totals; all 18 runs succeeded. In the second round the alarm task started with the first round's alarm still on the phone, which cost it three extra calls. Much of the gap comes from doing less per task: actions answer with only what changed, several steps go in one call, and alarms, timers and calendar events open already filled in. Input tokens count the cached ones too. The last row is not a surprise of these runs: the other two tools work on the screen you look at, by design, and the harness sends them to the home screen before each task. Tasks, harness and run summaries are in [`bench/`](bench/).

**A second agent.** Everything above was measured with one agent, the one the tool was built with. So the whole set of 176 tasks was run once more through Codex (gpt-6.2-sol at high effort), which had never been used on it. Codex finished 173 of them and stopped at the other three, the same three where Claude Code stops, because the task has to stop there: an app that closes itself while debugging is on, a privacy notice only the owner can accept, and a password. It took 5,416 s (31 s per task) and 1,329 model calls (7.6 per task), where the latest Claude Code run of each task adds up to 3,383 s and 1,017 calls. Most of that gap is the agent and not the tool: Codex made about as many tool calls (5.6 per task against 5.0) and spent longer on each model call. What it found in the tool was in the packaging: Codex asks its user before every tool that does not say it is read-only, and the tools did not say, so out of the box every read of the screen needed a yes (fixed in v0.1.31).

The six tasks of the table were run through Codex as well:

| Six tasks through Codex | mobile-mcp 1.0.21 | pua-android |
| --- | --- | --- |
| Wall time | 310 s | 125 to 133 s |
| Model calls | 69 | 30 to 34 |
| Input tokens | 1.92M | 0.58M to 0.66M |

Both finished all six, mobile-mcp on the owner's screen again. Codex puts over 15,000 tokens of its own into every model call, whatever the tool, which is why the token gap is narrower here than with Claude Code. agent-device is missing from this table: its run was spoiled by a helper that the tool before it had left on the phone, and it will be repeated.

A wider set of 176 task kinds (settings, notes, web pages and forms, maps, shopping, documents, tasks that carry something from one app to another) is run after every batch of changes, and each failure or slow run is read and fixed before the next. That history, with per-release numbers, is in [`bench/README.md`](bench/README.md), and [CHANGELOG.md](CHANGELOG.md) says what each release changed.

These are small samples on one phone. Run the harness on yours and open an issue with what you see.

## Known limits

- Some banking and payment apps refuse to start while USB or wireless debugging is on. This applies to every adb-based tool, and `doctor` lists the ones it knows about.
- Only one tool can use UI automation on a phone at a time. Stop other phone tools first (`uiautomator`, mobile-mcp, agent-device, Appium). `doctor` finds them.
- A locked phone takes no touches, so gestures by coordinates and drags are refused there, buttons in web pages may not react (Chrome only reacts to a real touch), and a long press goes in a way some apps handle differently. Text that has no keys (Korean, emoji) cannot be typed into apps that only accept pasted text, because Android blocks the clipboard on a locked phone. Actions on elements of apps, links in web pages (opened by their address) and ASCII text work. pua-android tells the agent when a step could not be done or may not have taken. On the test phone, 8 of 9 tasks passed with the phone asleep and locked; the ninth needed Korean text.
- While the agent works on a locked phone, the lock screen is lit, and on the test phone the PIN prompt came up now and then. Why is not understood yet. Unlock the phone if that bothers you.
- Web pages do not say whether their checkboxes and radio buttons are on, and often not what they are called: Chrome only reports that to a screen reader. pua-android tells the agent, which then looks at a screenshot.
- An app is muted while the agent has it open, and gets its sound back when you start using it on your own screen or when the session ends. Versions up to v0.1.22 gave the sound back in a way the phone did not honor, so apps the agent had opened stayed silent, also after a restart of the phone. If that happened to you, update and run `pua-android stop` once: it gives every app its sound back. It does that for every app whose sound is switched off by that setting, also one it did not mute itself, since the phone has no screen where you could see or undo it.
- Versions up to v0.1.28 went on listing an app as if it were still on the agent screen after you had opened it yourself. Update if you run one.
- In a drag on a web page, Chrome on Android hands over plain text only. A page that passes anything else with the drag (HTML, for one) gets its drop with that part empty. Seen with the tool's own drags, not compared with a finger.
- Sliders in web pages cannot be set by value, only by a tap at the right point: the browser does not report their range. Opening and closing hours and result cards in Google Maps, among others, carry no text for tools and are read from screenshots.
- What the agent searches for goes into your own app histories.
- Screens without an accessibility tree (maps, games, some web views) are read from screenshots, which costs more tokens.
- Tested on one phone so far. Reports from other models and Android versions are welcome.

## Uninstall

```sh
pua-android stop                                   # end the session; apps get their sound back
claude mcp remove pua-android                      # and: codex mcp remove pua-android
adb shell rm -f /data/local/tmp/pua-server-*.jar /data/local/tmp/pua-server.log /data/local/tmp/pua-android-muted
rm ~/.local/bin/pua-android
rm -r ~/.config/pua-android ~/.cache/pua-android   # your limits, known phones, the last screens the CLI read
```

On Windows the binary is in `%LOCALAPPDATA%\Programs\pua-android` (also on your user PATH), and the other two folders are `%AppData%\pua-android` and `%LocalAppData%\pua-android`. Nothing else is left on the phone: there was never an app. If you no longer need debugging, run `pua-android wifi --off` before removing the binary, turn off USB debugging, and use "Revoke USB debugging authorizations" in Developer options to forget the computer.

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

## Contributing

Reports from other phones are especially welcome: open a device report issue, also when everything works. [CHANGELOG.md](CHANGELOG.md) lists what each release changed. See [CONTRIBUTING.md](CONTRIBUTING.md) for building and testing, and [SECURITY.md](SECURITY.md) for reporting a way around the limits.

## License

[Apache-2.0](LICENSE)
