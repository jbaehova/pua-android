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

## The phone-side server

The helper is a small Java program that runs with `app_process` under the shell user, the same way `adb shell` does. It is committed as a built jar and embedded in the binary. It reads the screens, sends touches and keys, enforces the owner's [limits](limits.md), and exits when its work is done.

How the project got here, and what the phone taught along the way, is in [the story](story.md).
