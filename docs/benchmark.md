# Benchmark

Everything measured so far, on one phone: a Galaxy S25 with One UI 9 and Android 17, in December 2026. These are small samples. The harness is in [`bench/`](../bench/), so you can run it on your own phone.

## Six everyday tasks, three tools

An alarm, a timer, dark mode, a note with Korean text, a calendar event and a calculation, in system apps. Each was done by Claude Code in headless mode with Opus at high effort, with only the tool's MCP server attached. Same phone, same prompts.

| Six tasks, total | mobile-mcp 1.0.21 | agent-device 0.21.46 | pua-android |
| --- | --- | --- | --- |
| Wall time | 230 s | 224 s | 73 to 80 s |
| Model calls | 58 | 83 | 24 to 26 |
| Input tokens | 1.82M | 5.07M | 0.21M to 0.23M |
| Runs that took over the owner's screen | 6 of 6 | 6 of 6 | 0 of 18 |

The other tools were run once per task. pua-android v0.1.4 was run for three rounds, and the ranges are the three round totals; all 18 runs succeeded. In the second round the alarm task started with the first round's alarm still on the phone, which cost it three extra calls. Input tokens count the cached ones too.

Much of the gap comes from doing less per task: actions answer with only what changed, several steps go in one call, and alarms, timers and calendar events open already filled in.

The last row is not a surprise of these runs: the other two tools work on the screen you look at, by design, and the harness sends them to the home screen before each task.

## The same six tasks through Codex

| Six tasks through Codex | mobile-mcp 1.0.21 | pua-android |
| --- | --- | --- |
| Wall time | 310 s | 125 to 133 s |
| Model calls | 69 | 30 to 34 |
| Input tokens | 1.92M | 0.58M to 0.66M |

Both finished all six, mobile-mcp on the owner's screen again. Codex puts over 15,000 tokens of its own into every model call, whatever the tool, which is why the token gap is narrower here than with Claude Code.

agent-device is missing from this table: its run was spoiled by a helper that the tool before it had left on the phone, and it will be repeated.

## 176 task kinds, two agents

A wider set covers settings, clocks, notes, sliders, reordering by drag, date and time pickers, web pages and web forms, long pages, PDFs, maps, shopping, video, documents, contacts, tasks that carry something from one app to another, and a message to the owner's own chat. It is run after every batch of changes, and each failure or slow run is read and fixed before the next.

| All 176 tasks, pua-android | Claude Code (Opus, high effort) | Codex (gpt-6.2-sol, high effort) |
| --- | --- | --- |
| Tasks done | 173 | 173 |
| Wall time | 3,383 s | 5,416 s |
| Per task | 19 s | 31 s |
| Model calls | 1,017 | 1,329 |
| Tool calls | 884 | 981 |
| Screenshots | 78 | 89 |

The Claude Code column adds up the latest run of each task. The Codex column is one round with the build after v0.1.30.

Both agents stop at the same three tasks, because the task has to stop there: an app that closes itself while debugging is on, a privacy notice only the owner can accept, and a password.

Most of the gap between the agents is the agent and not the tool. Codex made about as many tool calls (5.6 per task against 5.0) and spent longer on each model call. It also writes a line of its own before the first tool call and after the last, each a model call. Everything before this round was measured with one agent, the one the tool was built with, so this round was also a check that nothing in the set works for one agent only. Nothing did.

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

## A locked phone

Nine tasks were run with the phone asleep and locked. Eight passed. The ninth needed Korean text in an app that only accepts pasted text, and Android blocks the clipboard on a locked phone. See [Known limits](known-limits.md).

## Method

- Each run uses the agent in headless mode with no built-in tools, so it can only use the phone tools, and every tool definition is loaded up front as it ships.
- Wall time, model calls, tool calls, screenshots and tokens are taken from the agent's own stream.
- A task that changes a setting says to put back what it found, and the harness checks the real setting afterwards.
- Tasks, the harness and one summary line per run are in [`bench/`](../bench/). The per-release history is in [`bench/README.md`](../bench/README.md), and [CHANGELOG.md](../CHANGELOG.md) says what each release changed.

Run the harness on your phone and open an issue with what you see.
