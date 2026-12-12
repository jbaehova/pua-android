# Daily use

The agent works on its own hidden screen. These are the moments where you and the agent meet.

## You and the agent

- **Hand over and take back.** When a step needs you (a login, a payment, a one-time code), the agent calls `handoff`: the app moves from its hidden screen to yours. When you are done, the agent opens the app again and continues in the same place.
- **Open the same app yourself.** When you open an app the agent is working in, the phone moves it to your screen. The agent is told that you have it, and its taps on that app are refused.
- **Pause.** `pua-android pause` stops the agent from acting: a step that is running finishes, and nothing after it starts. It can still read screens. `pua-android resume` lets it continue.
- **Stop.** `pua-android stop` ends the session, removes the hidden screen and gives every app the agent opened its sound back. The same happens by itself a minute after the last agent is gone, when the cable is pulled, and when the phone side is killed.

## What happens on your screen

Apps the agent opens run on a hidden background display, muted. You keep using the phone, and most things also work while it is locked.

- A few apps refuse a second display and come up on yours. The agent is told when that happens.
- If the screen is off, pua-android turns it on at the lock screen for as long as the agent works and off again afterwards. Nothing is unlocked, but you will see the screen light up.
- What the agent searches for goes into your own app histories.

## Without the cable

With the phone on USB and on the same Wi-Fi as the computer, run this once:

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

| Option | What it does |
| --- | --- |
| `--main` | Uses your own screen, not the agent screen |
| `--serial ID` | Picks a phone when several are connected (or set `ANDROID_SERIAL`) |
| `--coords` | Shows element coordinates |
| `--scroll` | With a label: scrolls down to find the element when it is not on screen |

The agent's side of this is in [MCP tools](tools.md).
