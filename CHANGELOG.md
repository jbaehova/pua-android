# Changelog

What changed in each release, newest first. Benchmark runs, documentation and build changes are left out: the
[commit history](https://github.com/jbaehova/pua-android/commits/main) has them.

## v0.1.35 (2026-12-25)

The agent types without a word on your screen.

**Fixed**

- Each time the agent entered text, a small "Copied." came up on the owner's own screen, over whatever was there. Text goes into an app through the clipboard, and the phone announced it. Now it is told not to. As before, the owner's own clip is put back afterwards.

## v0.1.34 (2026-12-12)

Nothing new to learn in this one: it makes what was there safer and cheaper.

**Fixed**

- A tap could open another row than the one the agent had read. Lists reuse the views of their rows, and when a list moved between a read and the tap (a message came in, something was deleted, the list was still loading), the ref of a row led to the row that had taken its place. Now a ref belongs to its row: it is followed to where the row is, or the action is refused, nothing is done, and the agent gets the new screen.
- A label that several elements have, such as the "Delete" of five rows, is no longer settled by taking the first. Nothing is done, and the answer lists the elements with the row each one is in.
- Typing into a field by its name goes to the field when something else has the same name. A tap on "7" goes to the key when a display shows a 7.
- When the phone side is killed, the apps it muted get their sound back within a moment. They used to stay silent until the next session. An empty Settings window that stayed behind, and kept the hidden screen alive, is removed too.
- `pua-android stop` ends with an error when something is left on the phone. It used to say so and report success.
- A list whose rows all read the same was taken to be at its end. And after a search or a long read that began in the middle of a list, the agent was told that the screen was back where it started when it was not: that is checked now.

**Changed**

- Since v0.1.33 an action can answer with an image of the screen, and the agent asked for one far more often than it needed. It is now told when the text is enough. Fifteen tasks that had used many: 42 images instead of 114, 395 s instead of 451 s, and 30% cheaper. On maps and pictures it still asks.

## v0.1.33 (2026-12-12)

The first release with an outside contribution: #3 by @spark142857142857, found and tested on a Galaxy S26+ and checked on the S25.

**Fixed**

- Opening a web address took the owner's own browser window. Chrome or Samsung Internet moved from the owner's screen to the agent screen, and after the session it was gone from the owner's recent apps. Now Chrome opens the agent's pages in a Custom Tab and Samsung Internet in a window of its own, and the owner's window stays where it was. A Custom Tab has no tabs, bookmarks list or Incognito: for those the agent opens Chrome by name, and its "Open in Chrome browser" menu item, which would bring the owner's window over, is refused.
- An app's sound setting is put back to what it was before the session, not switched on. The end of a session used to switch sound on for every app that had it off, including settings the owner had chosen. `doctor` lists the apps whose sound is off, as information.

**New**

- `open`, `act`, `batch`, `press` and `gesture` take `screenshot: true` and answer with an image of the result in the same call, for maps and other drawn screens.
- `open` lists every settings page it can open.
- The Play Store opens by name ("play store", "플레이스토어"), and `market://search?q=` opens it at a search. Its Korean chart labels are explained to the agent.
- A batch step can scroll the screen without naming an element.

## v0.1.32 (2026-12-10)

**New**

- `messagingApps` in the config file names more apps where Send and Enter work only in a chat you allowed: a messenger the built-in list does not know.
- Two agents can share one phone. A session that ends used to stop the phone side under the other one, which then started over with new refs. Now it leaves the phone side running while another session uses it. `pua-android stop` still ends it for everyone.

**Fixed**

- The check on Send took any text near the top of a chat for the chat's name, so a pinned notice or a banner that said an allowed chat's name unlocked sending in another chat. Only the title row counts now: the back button, the name and the buttons beside it.
- The phone side ends after a minute with nobody connected. On a sleeping phone that minute was counted only while the phone was awake, so it could stay much longer.

## v0.1.31 (2026-12-09)

The first release measured with a second agent. All 176 tasks were run through Codex, and Codex reviewed the code.

**New**

- The tools that only look (observe, wait, apps) say so to the agent's host. Codex asks its user before every tool that does not, so reading the screen no longer needs a yes each time. The tools that act still do. The README says how to allow them, under Approvals.
- The release you run is reported to the agent's host, and each release page says what changed.
- The instructions agents read say that `open` takes a web address directly. Codex used to open the browser and type the address into its bar: on seventeen tasks run before and after, it went from 525 s to 449 s.
- `setup --print` is a real preview: it changes nothing and no longer starts the helper on the phone. `setup --serial ID` puts the chosen phone into the entry it adds, and an old entry that points at another binary is named.

**Fixed, found by the review**

- A ref read from your own screen was acted on there even when the call was for the agent screen. A ref now belongs to the screen it was read from.
- A fallback tap skipped the checks for payment and send buttons, and a double tap checked its point only once.
- A screenshot could show a blocked app whose text was kept from the agent, and a settings page opened without the blocked check.
- Text for a field that did not take the keyboard could go to a password field that had it.
- `pause` waited for a running batch to finish. It takes effect at once now: the running step ends and the next is refused.
- A screen scroll could move an app you had taken to your screen, and a tap could reach it before the tool noticed.
- After the phone side restarted, a call was run again with refs from before.
- A label such as "Remove | Alice" took the first row that starts with Remove. It goes to the row that reads that way.
- A batch step with a parameter missing hid the steps that had already run.
- A view that held more than one read lists (a wide table, the end of a long page) could not be read to its end, because nothing scrolled any more. `observe` with `more` now reads on through it. The task that showed it went from 62 s and 13 model calls to 28 s and 6 with Codex.
- `wifi --off` said it had turned wireless debugging off without asking the phone.
- The screen cache of the command line tool was readable by other users of the computer.

## v0.1.30 (2026-12-09)

**New**

- Keys for the end and the top of a page, and a batch says where its scrolls reached the end.

**Fixed**

- A ref follows the row it named when a list redraws its rows in other views.
- A long text is listed whole, a line per paragraph, not cut at 500 characters.
- An app is opened by a longer word its package name starts with, when only one app fits.

## v0.1.29 (2026-12-08)

**Fixed**

- An app the owner took is no longer read or tapped as if it were on the agent screen.

## v0.1.28 (2026-12-08)

**Fixed**

- A screen scroll moves the window on top, not the list behind it.

## v0.1.27 (2026-12-08)

**Fixed**

- A page that ticks from several nodes at once is seen as ticking again.

## v0.1.26 (2026-12-08)

**Fixed**

- An animation is no longer read as a screen that keeps updating.

## v0.1.25 (2026-12-07)

**Fixed**

- A tap on a web page is no longer lost to the touch that follows it.

## v0.1.24 (2026-12-07)

**New**

- Press a letter or digit key, for pages that listen for keys.

## v0.1.23 (2026-12-07)

**Fixed**

- Give apps their sound back for real after the agent used them.
- Typing into Google Docs, and where to tap a web slider.
- Do not tap an element that only contains the label asked for.

## v0.1.22 (2026-12-07)

**Fixed**

- Wait for an app that has just started to draw its first screen.
- Open an app by the name in its package when its label is in another script.

## v0.1.21 (2026-12-07)

**New**

- Booking, reserving and calling a taxi need the owner too.

## v0.1.20 (2026-12-07)

**Fixed**

- Press Enter and tap in windows that refuse injected input.

## v0.1.19 (2026-12-07)

**New**

- Name web buttons that open a menu.

**Fixed**

- Wait for the new page after a tap on a web link.

## v0.1.18 (2026-12-07)

**Fixed**

- After scrolling a long web page, answer with the part now in view.

## v0.1.17 (2026-12-07)

**Fixed**

- Mute every app on the agent screen, also one that a link went to.

## v0.1.16 (2026-12-07)

**New**

- Wait for a spinner to go before answering.
- Wake a sleeping phone for the agent, and let it sleep again.

**Fixed**

- Reuse one browser tab for the links an agent opens.
- Find labels the way a read shows them, and scroll back after a failed search.

## v0.1.15 (2026-12-07)

**New**

- A stale ref or a missing label comes back with the screen as it is now.

**Fixed**

- No swipe back up, so a scroll can never pull to refresh.

## v0.1.14 (2026-12-06)

**New**

- One line for a tappable wrapper around a labeled icon.
- Wait for what a link into an app loads, and join web buttons into lines.
- List long web pages from what is in view, and never pull to refresh.

**Fixed**

- Do not guess among several elements that only contain a label.
- Say when the phone is locked, in doctor and in the smoke check.
- Gestures by coordinates on a locked phone fail with a reason.

## v0.1.13 (2026-12-06)

**Fixed**

- Scroll what really scrolls, and never a number picker.

## v0.1.12 (2026-12-06)

**New**

- Shorter screenshot answers, scrolling without a target, wait on window titles.

## v0.1.11 (2026-12-06)

**Fixed**

- Read screens whose content hangs under an element that says it is hidden.
- Wait does not count text inside input fields.

## v0.1.10 (2026-12-06)

**New**

- Show a tappable row of plain texts as one line.
- Follow web links on a locked phone by opening their address.
- Fill web forms, and wait for web pages to say what changed.

## v0.1.9 (2026-12-06)

**New**

- Sliders, drag, and gestures from one element to another.

## v0.1.8 (2026-12-06)

**New**

- Read web pages as text, tap them by touch, and stop waiting on screens that tick.

## v0.1.7 (2026-12-06)

**New**

- Tips for apps that hide what agents are asked for.

## v0.1.6 (2026-12-06)

**Fixed**

- Do not show a handed-off app on the agent screen.

## v0.1.5 (2026-12-06)

**New**

- Open links at the right app and test the session layer.

## v0.1.4 (2026-12-06)

**New**

- Shortcuts for alarms, timers and calendar events.

## v0.1.3 (2026-12-06)

**New**

- Multi-screen reading, setup command and friendlier typing.

## v0.1.2 (2026-12-06)

**New**

- Pause, resume and handoff to the owner.

## v0.1.1 (2026-12-06)

**New**

- Number pickers, reliable web page scrolling and scroll-to-find.

## v0.1.0 (2026-12-06)

**New**

- First release: an MCP server and a command line tool that give an agent a hidden screen on your own Android phone.
