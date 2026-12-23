# Benchmark

Everything measured so far, on one phone: a Galaxy S25 with One UI 9 and Android 17, in December 2026. These are small samples. The harness is in [`bench/`](../bench/), so you can run it on your own phone.

## Six everyday tasks, seven tools, two agents

An alarm, a timer, dark mode, a note with Korean text, a calendar event and a calculation, in system apps. Seven tools that let an agent drive an Android phone over MCP did the same six, with the same prompts, on the same phone, in one night: first with Claude Code (Opus, high effort), then with Codex (gpt-6.2-sol, high effort). The agent had only the tool's MCP server, nothing else. Every run of every tool finished its task.

| Six tasks, Claude Code | Wall time | Model calls | Input tokens |
| --- | --- | --- | --- |
| **pua-android** | 67 s | 24 | 0.23M |
| mobile-mcp | 216 s | 50 | 1.44M |
| agent-device | 272 s | 102 | 6.44M |
| android-pilot | 284 s | 56 | 0.57M |
| Android-MCP | 351 s | 69 | 1.84M |
| Appium MCP | 436 s | 203 | 9.37M |
| Maestro | 468 s | 77 | 2.87M |

| Six tasks, Codex | Wall time | Model calls | Input tokens |
| --- | --- | --- | --- |
| **pua-android** | 123 s | 35 | 0.70M |
| mobile-mcp | 247 s | 53 | 1.45M |
| agent-device | 424 s | 111 | 3.61M |
| Appium MCP | 503 s | 144 | 4.44M |
| Android-MCP | 573 s | 76 | 1.86M |
| Maestro | 703 s | 98 | 2.97M |
| android-pilot | 775 s | 72 | 1.34M |

The rows are in order of wall time. Per task:

| Claude Code | calculator | dark mode | timer | calendar | alarm | note |
| --- | --- | --- | --- | --- | --- | --- |
| **pua-android** | 13 s | 9 s | 9 s | 10 s | 6 s | 20 s |
| mobile-mcp | 46 s | 20 s | 19 s | 62 s | 39 s | 29 s |
| agent-device | 10 s | 14 s | 16 s | 41 s | 27 s | 162 s |
| android-pilot | 20 s | 20 s | 59 s | 28 s | 53 s | 105 s |
| Android-MCP | 37 s | 41 s | 47 s | 103 s | 57 s | 65 s |
| Appium MCP | 37 s | 43 s | 53 s | 101 s | 66 s | 136 s |
| Maestro | 57 s | 33 s | 65 s | 131 s | 81 s | 102 s |

| Codex | calculator | dark mode | timer | calendar | alarm | note |
| --- | --- | --- | --- | --- | --- | --- |
| **pua-android** | 18 s | 16 s | 23 s | 15 s | 28 s | 24 s |
| mobile-mcp | 41 s | 23 s | 26 s | 72 s | 45 s | 40 s |
| agent-device | 34 s | 25 s | 49 s | 75 s | 91 s | 149 s |
| Appium MCP | 41 s | 42 s | 44 s | 97 s | 52 s | 227 s |
| Android-MCP | 45 s | 73 s | 86 s | 226 s | 54 s | 90 s |
| Maestro | 65 s | 57 s | 60 s | 140 s | 78 s | 304 s |
| android-pilot | 121 s | 32 s | 69 s | 54 s | 78 s | 422 s |

What the numbers say:

- pua-android took 67 s where the next fastest took 216 s with Claude Code, and 123 s against 247 s with Codex. It also used the fewest model calls and input tokens with both agents.
- The Korean note is where the others lose most. Android-MCP and android-pilot type only Latin text by themselves, and their agents found other ways in, such as sending the text to Keep through a shell command. pua-android types Korean with the phone's own keyboard.
- The calendar event is the other one. pua-android opens the event form already filled in. android-pilot's agent did the same through its shell tool, and was the second fastest at that task with Claude Code.
- Every other tool works on the screen the owner looks at, by design, so all 72 of their runs took the owner's screen. pua-android works on its own hidden display: 0 of 12. Projects that also give the agent a hidden screen were not measured.

What each tool is and what it leaves on the phone:

| Tool | Version | Made for | On the phone |
| --- | --- | --- | --- |
| [mobile-mcp](https://github.com/mobile-next/mobile-mcp) | 1.0.21 | Agents driving apps on phones and emulators | A helper process that stays for half an hour after a run |
| [agent-device](https://github.com/callstack/agent-device) | 0.21.46 | Coding agents, with a CLI and a Node API | A snapshot helper app |
| [Android-MCP](https://github.com/CursorTouch/Android-MCP) | 0.3.0 | Agents on Android over adb | Nothing |
| [android-pilot](https://github.com/minhalvp/android-mcp-server) | 0.2.0a3 | Agents on Android over adb, with element refs | Nothing |
| [Appium MCP](https://github.com/appium/appium-mcp) | 3.0.0 | Test automation | Three driver apps, and three system settings it changes for them |
| [Maestro](https://github.com/mobile-dev-inc/Maestro) `maestro mcp` | CLI 2.13.0 | Test automation | Two driver apps |
| pua-android | v0.1.31 and v0.1.32 | Your own phone, used while you use it | A helper process while a session runs, nothing after |

Only one program can drive a phone's UI at a time, and Maestro's and Appium's drivers keep it until they are stopped. The harness stops every tool's leftovers before the next tool and checks that the phone is clean (`bench/free-automation.sh`). After the runs the driver apps were uninstalled and Appium's settings removed.

Each tool ran each task once, so a single slow run counts in full. pua-android's own earlier rounds on these tasks are the spread to expect: 73 to 80 s over three rounds with Claude Code at v0.1.4, 123 to 133 s over three with Codex.

## 176 task kinds, two agents

A wider set covers settings, clocks, notes, sliders, reordering by drag, date and time pickers, web pages and web forms, long pages, PDFs, maps, shopping, video, documents, contacts, tasks that carry something from one app to another, and a message to the owner's own chat. It is run after every batch of changes, and each failure or slow run is read and fixed before the next.

| All 176 tasks, pua-android | Claude Code (Opus, high effort) | Codex (gpt-6.2-sol, high effort) |
| --- | --- | --- |
| Tasks done | 173 | 173 |
| Wall time | 3,017 s | 5,416 s |
| Per task | 17 s | 31 s |
| Model calls | 933 | 1,329 |
| Tool calls | 784 | 981 |
| Screenshots | 300 | 89 |

The Claude Code column is one round with the build that became v0.1.34. Its last change came out of that round, so 23 of the tasks were run again after it, and those count with their second run. The Codex column is one round with the build after v0.1.30. Since v0.1.33 an action can answer with a screenshot of its result, which saves a call and is why the Claude Code column has more of them: it was 78 before, with 884 tool calls and 3,383 s.

Both agents stop at the same three tasks, because the task has to stop there: an app that closes itself while debugging is on, a privacy notice only the owner can accept, and a password.

Most of the gap between the agents is the agent and not the tool. Codex made somewhat more tool calls (5.6 per task against 5.0 for Claude Code with the builds of that time) and spent longer on each model call. It also writes a line of its own before the first tool call and after the last, each a model call. Everything before this round was measured with one agent, the one the tool was built with, so this round was also a check that nothing in the set works for one agent only. Nothing did.

What Codex found in the tool was in the packaging: it asks its user before every tool that does not say it is read-only, and the tools did not say, so out of the box every read of the screen needed a yes. Fixed in v0.1.31.

## What a fix is worth

Every slow run is read. These are tasks measured before and after the change that came out of the reading.

| Task | Before | After | Release |
| --- | --- | --- | --- |
| A page that grows as it is scrolled | 127 s, 24 model calls, 13 screenshots | 23 s, 4 calls, none | v0.1.30 |
| The end of a long page | 51 s, 11 calls | 13 s, 5 calls | v0.1.30 |
| A wide table, through Codex | 62 s, 13 calls | 28 s, 6 calls | v0.1.31 |
| Twelve reading and list tasks | 219 s, 64 calls | 186 s, 57 calls | v0.1.30 |
| Seventeen tasks through Codex, after `open` said it takes an address | 525 s, 106 calls | 449 s, 102 calls | v0.1.31 |
| The 140 tasks of v0.1.24, run again at v0.1.28 | 2,805 s, 71 screenshots | 2,684 s, 57 screenshots | v0.1.28 |
| Fifteen tasks with many screenshots, after the agent was told when text is enough | 451 s, 114 screenshots | 395 s, 42 screenshots | v0.1.34 |

## A locked phone

Nine tasks were run with the phone asleep and locked. Eight passed. The ninth needed Korean text in an app that only accepts pasted text, and Android blocks the clipboard on a locked phone. See [Known limits](known-limits.md).

## Method

- Each run uses the agent in headless mode with no built-in tools, so it can only use the phone tools, and every tool definition is loaded up front as it ships.
- Wall time, model calls, tool calls, screenshots and tokens are taken from the agent's own stream.
- A task that changes a setting says to put back what it found, and the harness checks the real setting afterwards.
- Tasks, the harness and one summary line per run are in [`bench/`](../bench/). The per-release history is in [`bench/README.md`](../bench/README.md), and [CHANGELOG.md](../CHANGELOG.md) says what each release changed.

Run the harness on your phone and open an issue with what you see.
