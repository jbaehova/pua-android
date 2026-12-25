<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg">
    <img src="assets/logo-light.svg" width="230" alt="A pen sketch of the Android robot as a marionette, hung by three strings from a crossed wooden bar, with crosses for eyes.">
  </picture>
</p>

<h1 align="center">pua-android</h1>

<p align="center">
  <b>Phone Use Agent for Android.</b><br>
  Your AI agent uses the apps on your own Android phone,<br>
  on a screen you do not see, while you keep using the phone.
</p>

<p align="center">
  <a href="https://jbaehova.github.io/pua-android/">Website</a>&nbsp;&nbsp;&nbsp;
  <a href="docs/install.md">Install</a>&nbsp;&nbsp;&nbsp;
  <a href="docs/quickstart.md">Quick start</a>&nbsp;&nbsp;&nbsp;
  <a href="docs/benchmark.md">Benchmark</a>&nbsp;&nbsp;&nbsp;
  <a href="docs/limits.md">Safety and limits</a>&nbsp;&nbsp;&nbsp;
  <a href="CHANGELOG.md">Changelog</a>
</p>

<p align="center">
  <a href="https://github.com/jbaehova/pua-android/releases/latest"><img src="https://img.shields.io/github/v/release/jbaehova/pua-android?color=111111&label=release" alt="Latest release"></a>
  <a href="https://github.com/jbaehova/pua-android/actions/workflows/ci.yml"><img src="https://github.com/jbaehova/pua-android/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/jbaehova/pua-android?color=111111" alt="Apache-2.0 license"></a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screens-dark.gif">
    <img src="assets/screens-light.gif" width="440" alt="Two phone screens side by side. On the left, your screen keeps playing a video. On the right, the agent's hidden screen finds a ramen place on a map, saves a dinner to the calendar and adds two items to a shopping list, with the tool calls it makes listed below.">
  </picture>
</p>
<p align="center"><sub>An illustration of three requests, with the tool calls the agent makes. A recording of a real run is <a href="#a-real-run">further down</a>.</sub></p>

## What it is

Your phone already has what an agent lacks: your apps, signed in. pua-android connects any AI agent to that phone, over MCP or the command line.

Many phone tools get at your apps by taking the screen you look at. pua-android gives the agent a display of its own that no screen is attached to, so it does not take your screen, your keyboard or your sound. When a step is yours (a login, a payment, a one-time code), it hands the app over to your screen, and goes on from the same place when you are done.

## What you can ask

| Ask your agent | It took |
| --- | --- |
| Set an alarm for 7:30 on weekdays. | 6 s |
| Search Coupang for a power bank, sort by lowest price and name the first result that is not an ad. | 16 s |
| Look up the population of Busan on Wikipedia and save it as a note in Google Keep. | 21 s |
| Which is rated higher on the Play Store, Signal or Telegram? | 32 s |
| Find the fastest transit route from Gangnam Station to Seoul Station in Naver Map. | 35 s |

Five of the 176 kinds of task it is tested on, shortened here, with the time one run took through Claude Code on 12 December 2026. The full prompts are in [`bench/tasks.json`](bench/tasks.json).

## What you do not need

| You do not need | Because |
| --- | --- |
| An app on the phone | There is no APK. The computer pushes a small helper over adb. It runs as the shell user and exits when the session ends. |
| An accessibility permission | Nothing to enable, and the accessibility services you already run keep running. |
| A special keyboard | Korean and other languages are typed as they are, with your own keyboard left in place. |
| Node or Python | One binary for macOS, Linux and Windows. The only other thing it needs is `adb`. |
| Root | The helper has the rights of `adb shell`, no more. |
| An account or a key | pua-android has no model and no server of its own. It talks to the phone through adb and to your agent over stdio, and connects to nothing else. |
| Your screen | The agent's apps run on the hidden display, muted. Most things also work while the phone is locked. |

## Measured

Six everyday tasks in system apps (an alarm, a timer, dark mode, a note in Korean, a calendar event, a calculation), done by Claude Code through each of seven tools that let an agent drive an Android phone over MCP. Same phone, same prompts, one night in December 2026. Every tool finished every task.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/benchmark-dark.svg">
    <img src="assets/benchmark-light.svg" width="860" alt="Totals for six tasks with Claude Code. Wall time: pua-android 67 seconds, the other six tools 216 to 468. Model calls: 24, against 50 to 203. Input tokens: 0.23 million, against 0.57 to 9.37 million. Runs that took over the owner's screen: 0 of 6 for pua-android, 6 of 6 for each of the others.">
  </picture>
</p>

Under a third of the time of the next fastest, and the fewest model calls and input tokens. Of the seven it was also the only one that left the owner's screen alone, which is no surprise: the other six work on the screen you look at, by design. A few other projects give the agent a hidden screen too. They were not measured.

| Also measured | What came out |
| --- | --- |
| **A second agent** | The same seven tools through Codex: 123 s for pua-android, against 247 s for the next fastest and up to 775 s. |
| **176 kinds of task** | Settings, web forms, long pages, maps, drags, shopping that must not buy. Claude Code and Codex both finish 173, and stop at the same three, where the task has to stop. |
| **What a fix is worth** | Every slow run is read and the tool is fixed, not the prompt. A page that grows as it is scrolled went from 127 s and 24 model calls to 23 s and 4. |

These are small samples on one phone, a Galaxy S25. [All the numbers and the method](docs/benchmark.md) are in the docs, and the harness is in [`bench/`](bench/) so you can run it on yours.

## Install

**macOS and Linux**

```sh
curl -fsSL https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.sh | sh
```

**Windows** (PowerShell)

```powershell
irm https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.ps1 | iex
```

The script downloads the binary for your machine from the latest release, verifies its SHA-256 checksum and puts it on your PATH. It is a single file, and the same command upgrades it.

Then two things on your side:

1. **adb on the computer.** `brew install --cask android-platform-tools`, `winget install Google.PlatformTools`, or `sudo apt install adb`.
2. **USB debugging on the phone.** Turn on Developer options, turn on USB debugging, plug the phone in and tap Allow.

[Install, step by step](docs/install.md) has the other systems, a manual download, uninstalling and building from source.

## Quick start

```sh
pua-android setup
```

It checks the phone and adds pua-android to Claude Code and Codex when they are installed. Then ask your agent:

> Open the calculator on my phone and work out 12 times 34.

The answer is 408, and your screen did not change while it was worked out. If something is not working, `pua-android doctor` checks adb, the phone and the setup, and says how to fix what it finds.

For any other agent that takes an MCP server config:

```json
{
  "mcpServers": {
    "pua-android": { "command": "pua-android", "args": ["mcp"] }
  }
}
```

An agent without MCP can do the same from a shell: `pua-android help` lists the commands.

More in the [quick start](docs/quickstart.md): adding it to an agent yourself, several phones, and approvals.

## Before you connect your phone

pua-android has no model and no account of its own: it is your agent's eyes and hands on the phone. Know what you are handing over.

- **What the agent reads goes to your agent**, and from there to its model provider, like anything else in the conversation.
- **Some things are refused on the phone**, where the agent cannot reach them: banking and password apps do not open, payment and booking buttons need you, password fields take no text, and messages go only to chats you list.
- **The limits are a seat belt, not a wall.** They go by package names and by what a button says. Connect a phone and accounts you would let the agent see.
- **USB debugging has to be on** while you use it. Turn it off when you do not.

[Safety and limits](docs/limits.md) says what is covered, what is not, and how to set the limits.

## How it works

```
Any AI agent
   |  MCP over stdio, or the CLI
pua-android on the computer        one Go binary
   |  one socket through adb (USB or Wi-Fi)
Server on the phone                pushed with adb, runs as the shell user, no APK
   |- reads the UI tree of every display
   |- creates the hidden agent display and captures it
   |- acts through accessibility actions, input events and the clipboard
```

pua-android is not a wrapper around the phone's stock command line tools. `adb` is only the cable, and the MCP SDK is the Go module's one direct dependency. The server on the phone and the binary on the computer are this project's own code, written for a phone that someone else is using at the same time:

- **It knows when a screen is ready.** The server follows accessibility events, with no fixed pauses, and tells a page that is loading from a stopwatch that never stops.
- **It says only what changed.** A screen becomes text, a web page becomes paragraphs, and an action answers with only what changed.
- **It checks its own actions.** A scroll that moved nothing and a text the app did not keep are caught on the phone, before the agent is told.

[Built, not wrapped](docs/how-it-works.md#built-not-wrapped) goes through the parts and why each one is there.

### A real run

<p align="center"><a href="https://jbaehova.github.io/pua-android/demo.mp4"><img src="assets/demo.webp" width="400" alt="Left: the owner's screen, where short videos of animals are swiped through. Right, at the same time: the agent's hidden screen, where Claude Code finds the fastest route from Gangnam Station to Seoul Station in Naver Map and draws it as a line map with twelve stations on excalidraw.com."></a></p>
<p align="center"><sub>Claude Code at work for 2 min 52 s, on a Galaxy S25. The videos on the owner's screen (swiped by a script here) go on, untouched. <a href="https://jbaehova.github.io/pua-android/demo.mp4">Larger and slower, as a video</a>.</sub></p>

## Docs

| Page | What is in it |
| --- | --- |
| [Install](docs/install.md) | The binary, adb, the phone, uninstalling, building from source |
| [Quick start](docs/quickstart.md) | Setup, the first request, adding it to an agent, approvals |
| [Daily use](docs/usage.md) | Handing over, pausing, stopping, working without the cable, the CLI |
| [MCP tools](docs/tools.md) | The nine tools and how a screen is read |
| [Safety and limits](docs/limits.md) | What you hand over, what is refused, the config file |
| [Known limits](docs/known-limits.md) | What does not work yet, and why |
| [Benchmark](docs/benchmark.md) | Everything measured so far, and the method |
| [How it works](docs/how-it-works.md) | The hidden display, and the parts that were written for it |
| [The story](docs/story.md) | One phone, a growing list of tasks, and every failure read |

## Status

Early development. Tested on one phone: a Galaxy S25 with One UI 9 and Android 17. It needs Android 11, and Android 14 or newer keeps the hidden display from taking focus or the keyboard from your screen.

Reports from other phones are especially welcome: open a device report issue, also when everything works. [CONTRIBUTING.md](CONTRIBUTING.md) has building and testing, and [SECURITY.md](SECURITY.md) says how to report a way around the limits.

## License

[Apache-2.0](LICENSE). pua-android is not made by Google or connected to it.

The Android robot is reproduced or modified from work created and shared by Google and used according to terms described in the [Creative Commons 3.0 Attribution License](https://creativecommons.org/licenses/by/3.0/).
