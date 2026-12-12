# MCP tools

Nine tools, with short definitions, so they cost little context in every model call.

| Tool | What it does |
| --- | --- |
| `observe` | Read a screen as elements with refs such as `@e12`, optionally with a screenshot. With `more`, it also scrolls down and reads several screens in one call |
| `open` | Start an app by name or package, open a URL, or open a settings page such as `settings:display`. App links go straight to a result (`nmap://search?query=서울역`, `coupang://search?q=..`, `market://search?q=..`). Chrome opens addresses in a Custom Tab, so your own Chrome window stays yours. Shortcuts set an alarm (`alarm:07:30?days=weekdays`), start a timer (`timer:3m`) or open a filled-in calendar event (`event:?title=..&start=2026-12-06T15:00`) in one step |
| `act` | Tap, long press, type, set text or scroll an element, by ref or by its visible text. With `scroll`, it scrolls down to find an element that is not on screen yet. On a slider, set text sets its value (`50%`) |
| `press` | Press a key such as back or enter |
| `gesture` | Tap, long press, double tap, swipe, drag, scroll or pinch, by coordinates or from one element to another, when no plain action fits. Drag reorders rows |
| `wait` | Wait until text appears or disappears, or pause for a set time |
| `batch` | Run up to 30 steps in order in one call, then answer once |
| `handoff` | Move the agent screen's app to your own screen, for a step only you can do (login, payment, a one-time code) |
| `apps` | List installed apps |

The tools that act (`open`, `act`, `batch`, `press`, `gesture`) take `screenshot: true` to answer with an image as well, for maps and other drawn screens.

`observe`, `wait` and `apps` only look, and say so to the agent's host. See [Approvals](quickstart.md#approvals).

## What an action answers

Every action waits for the screen to settle and answers with only what changed, so the agent rarely needs a separate read. A screen that never settles, such as a running stopwatch, is read after a moment instead of waited out.

App names are forgiving: "Google Calendar", "알람" and "카톡" all work, and a miss answers with the closest matches.

## How a screen is read

A screen comes back as text: one line per element, each with a ref such as `@e12` that the next action can name. In a list, a ref belongs to its row: if the list moves before the action, the action goes to where the row is now, or is refused when the row is gone. A label that several elements have is refused as well, with the ref and the row of each. Text in any language is typed as it is, with your own keyboard left in place.

Web pages are read as text too. A paragraph is one line with its links marked inline (`{@e41 capital}`), and short items in a row, such as a menu or a table row, share a line. An article or a search result page costs about half the tokens it would as one line per element. A long page is listed from what is in view, up to about 12,000 characters, with a count of what is above and below: scrolling moves on from there.

Screens without an accessibility tree (maps, games, some web views) are read from screenshots, which costs more tokens. [Known limits](known-limits.md) lists what else the agent cannot see.

## What the tools refuse

Banking and password apps, payment buttons, password fields and messages to chats you did not list are refused on the phone, whatever the agent asks for. See [Safety and limits](limits.md).
