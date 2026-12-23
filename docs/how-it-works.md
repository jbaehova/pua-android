# How it works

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

## A screen of its own

Android can show apps on more than one display. pua-android gives the agent a display that no screen is attached to, and starts the agent's apps there, muted. Your own screen, your keyboard and your sound are not involved, so you keep using the phone while the agent works.

On Android 14 or newer the hidden display cannot take focus or the keyboard from your screen. pua-android needs Android 11 at least.

## What you do not need

- **No app on the phone.** There is no APK to install. The computer pushes a small helper over adb, which runs under the shell user and exits when the session ends or after a minute without one.
- **No accessibility permission.** There is no accessibility service to enable, and the ones you already run keep running. Tools based on `uiautomator` switch them off while they read the screen.
- **No keyboard switch.** Korean and other languages are typed as they are, with your own keyboard left in place.
- **No Node or Python on the computer.** pua-android is one binary. The only other thing it needs is `adb`.
- **No giving up your screen.** Apps the agent opens run on the hidden display. A few apps refuse a second display and come up on yours: the agent is told when that happens.

## Doing less per task

Much of the gap in the [benchmark](benchmark.md) comes from doing less:

- An action answers with only what changed on the screen, so the agent rarely reads the screen again.
- Several steps go in one call with `batch`.
- An alarm, a timer or a calendar event opens already filled in.
- Web pages are read as paragraphs, not as one line per element.

## Built, not wrapped

The usual way to drive a phone from a computer is to put the phone's stock command line tools in a row: one to dump the screen, one to tap, one to take a picture, and a fixed pause between them. pua-android is not built that way. A phone that someone is using at the same time asks for things that row does not do: a display of its own, knowing when a screen is ready, and telling the agent only what changed.

It borrows two things. `adb` is the cable to the phone, and the MCP SDK is how it speaks to the agent: the Go module has no other direct dependency. What sits between them is this project's own code, about ten and a half thousand lines, a little more than half of it Java on the phone and the rest Go on the computer, tests not counted.

### On the phone

The helper is a server, not a script. It is a Java program that the computer pushes over adb and starts with `app_process` under the shell user, the same way `adb shell` runs a command. It opens its own connection to Android's UI automation service, with the flag that leaves your accessibility services on, and stays up for the session: a read or a tap is one line of JSON on an open socket, not a new process each time. It is committed as a built jar and embedded in the binary.

| Part | What it does | Why it is there |
| --- | --- | --- |
| [`Displays`](../server/src/dev/pua/server/Displays.java) | Creates the hidden display, starts apps on it, mutes them and captures its frames | The set of flags that keeps focus, the keyboard and the sound on your screen, also while the phone is locked, was found by trial on a real phone |
| [`Automation`](../server/src/dev/pua/server/Automation.java) | Reads the UI tree of every display and gives each element a ref such as `@e12` | A ref stays with the element it names from one read to the next, so an action can use what an earlier read showed |
| [`RefBook`](../server/src/dev/pua/server/RefBook.java) | Decides which element keeps which ref | A list shows other rows in the same views after it moves. A ref goes with the row, so "Remove" next to Alice never becomes "Remove" next to Carol |
| [`LabelSearch`](../server/src/dev/pua/server/LabelSearch.java) | Finds the element a label means | It does not guess: several equally good matches are an answer the agent gets, not a tap |
| [`Events`](../server/src/dev/pua/server/Events.java) | Follows accessibility events to tell when a screen has settled | No fixed pauses. It tells a page that is loading from a stopwatch that will never stop, and an animation from both |
| [`Input`](../server/src/dev/pua/server/Input.java) | Injects touches, gestures and keys into the display they are meant for | A browser can drop a tap when the next touch comes too soon, so the timing is kept here |
| [`Scroller`](../server/src/dev/pua/server/Scroller.java) | Scrolls, then checks that something moved | Some containers accept a scroll and move nothing |
| [`TextEntry`](../server/src/dev/pua/server/TextEntry.java) | Pastes, types or sets a text, whichever the app keeps, and checks the field | Korean goes in without a keyboard switch, and your clipboard is put back |
| [`Guard`](../server/src/dev/pua/server/Guard.java) and [`Policy`](../server/src/dev/pua/server/Policy.java) | Check every tap against the owner's [limits](limits.md), also a tap by coordinates | The limits sit on the phone, where no tool call gets around them |

A few chores at the edges still go through the phone's own shell commands: `am` to start an activity, `cmd package` to ask which app opens a link, `screencap` for a picture of your own screen.

### On the computer

| Part | What it does | Why it is there |
| --- | --- | --- |
| [`screen`](../internal/screen/screen.go) | Turns what the phone sends into text: one line per element, a web page as paragraphs, and after an action only what changed | This is where a screen gets cheap for an agent to read |
| [`session`](../internal/session/session.go) and [`mcpserver`](../internal/mcpserver/mcpserver.go) | The nine tools and the CLI, over one connection that comes back by itself | An agent gets the same phone whether it speaks MCP or runs a command |
| [`phone`](../internal/phone/phone.go) | Carries the helper inside the binary, pushes it, starts it and replaces one from another build | Nothing to install on the phone by hand |

### And the harness

The harness in [`bench/`](../bench/) is written here too. It gives a headless agent the phone tools and nothing else, runs a task, and records the time, the model calls and the tokens of every run. Most of the parts above were not planned up front: they are there because a run in that harness went wrong without them.

How the project got here, and what the phone taught along the way, is in [the story](story.md).
