# Benchmark harness

Runs phone tasks through pua-android or another tool, with Claude Code or Codex in headless mode as the agent, and records what each run costs. `smoke.sh` checks pua-android itself against a phone without a model.

## What it measures

For each run (`run.mjs`), from Claude Code's `stream-json` output:

- wall time, API time and turns
- model calls (distinct assistant message ids) and tool calls by name
- characters of text and number of images returned by tools
- token usage and cost as reported by Claude Code
- the final `RESULT:` line

With `--agent codex` the same fields come from Codex's JSON stream. That stream does not mark where one answer of the model ends, so model calls are counted from Codex's own session record (one token count per answer), and cost is not reported. Codex runs in a settings folder made for the run, with the owner's sign-in and the phone tools and nothing else: no shell, no plugins, no other servers.

Raw streams go to `results/raw/<tool>/`. One summary line per run is appended to `results/runs.jsonl`.

## Setup

- MCP configs are in `mcp/`, each with one server named `phone`. mobile-mcp and agent-device are pinned in `package.json` and installed locally with `npm install`. Android-MCP and android-pilot are run by `uvx` at a pinned version, and Appium MCP by `npx`. Maestro needs its CLI (`maestro`) on `PATH`, and Appium needs `ANDROID_HOME` set to an Android SDK folder that has `platform-tools` in it.
- Maestro and Appium install their driver apps on the phone on first use, and Appium also changes three `hidden_api_policy` settings. `compare.sh` puts those settings back when they were not there before. Uninstall the driver apps yourself afterwards (`adb shell pm list packages | grep -E 'maestro|appium'`).
- Only one program can drive the phone's UI at a time, and several tools keep their driver after a run. `free-automation.sh` stops every known leftover, and `batch.sh`, `cleanup.sh` and `timer-check.sh` call it first. `mcp/pua-android.json` runs this repository's build at `../bin/pua-android`, so run `make build` at the repository root first (or `go build -o bin/ ./cmd/pua-android`).
- pua-android runs on its own background display, so `run.mjs` skips the awake check and the Home key for it.
- Each run uses `--strict-mcp-config`, `--tools ""` (no built-in tools, so the agent can only use the phone tools), `--setting-sources local` and `ENABLE_TOOL_SEARCH=false`, so every tool definition is loaded up front as it ships.
- Model and effort default to Opus at high effort.
- For tools that drive the main screen, the phone must be awake and unlocked and each run starts with the Home key. During those runs `svc power stayon usb` keeps the screen on, and `svc power stayon false` restores it afterwards.

## Tasks

`tasks.json` holds the shared preamble and 176 tasks. T1 to T6 are the six everyday tasks in system apps that the comparison with other tools uses. The rest were added one kind at a time to find what breaks: Korean apps and maps, settings that are changed and put back, sliders, drags, pickers, web pages and forms, long pages, links from one app to another, and tasks that carry something from one app to the next. Task 4 uses Google Keep because Samsung Notes is not installed on the test phone. Tasks marked `private` have answers that hold the owner's own data or someone's name, so their answers are not stored.

A task that changes a setting says to put back what it found, and the batch commands check the real setting afterwards. Tasks never raise a volume. Tasks that create an alarm are not run on a locked phone without someone watching: a failed delete rings in the morning.

Checking and cleanup (run `cleanup.sh` after any batch that creates things, or the next run finds them):

- T1 alarm, T4 note and the T15 note: `cleanup.sh` removes them with pua-android's own CLI (`bin/pua-android`) on the agent screen, matching only these exact names. It never empties Keep's whole Trash.
- T5 calendar: `calendar-check.sh <baseline id> --delete` lists events created after the baseline id and deletes the task's event through the calendar provider.
- T3 dark mode: `run.mjs` polls `ui_night_mode` once a second and records the values it saw.

## Run

```sh
(cd .. && make build)                  # builds ../bin/pua-android
npm install                            # the other tools and the MCP client used by tools.mjs
node run.mjs mobile-mcp T6-calculator
node run.mjs pua-android T6-calculator --agent codex     # the same task through Codex (gpt-6.2-sol by default)
RUN_ARGS="--agent codex" ./batch.sh pua-android T1-alarm T2-timer   # a batch through Codex
./batch.sh agent-device T6-calculator T3-dark-mode T2-timer T5-calendar T1-alarm T4-note
./compare.sh mobile-mcp maestro pua-android   # the six tasks for each tool in turn, cleaning up after each
./compare.sh mobile-mcp:codex pua-android:codex
node compare-table.mjs --since 2026-12-10T13:00 --agent codex   # totals and per-task times of the latest runs
./repeat.sh pua-android 3              # the six tasks, three rounds, with cleanup after each round
./cleanup.sh                           # after any run that creates an alarm, note or event
./smoke.sh                             # scripted checks through the CLI, no model: a minute and a half
node tools.mjs mcp/pua-android.json    # tool definitions and their size
node summarize.mjs                     # table of results/runs.jsonl
```

## Rounds so far

The first lines of `results/runs.jsonl` are the comparison in the main README: mobile-mcp and agent-device once per task, pua-android v0.1.4 for three rounds. Lines without an `agent` field are Claude Code's.

The wider set, 176 tasks now, covers settings, clocks, notes, sliders, reordering by drag, date and time pickers, web pages and web forms, frames and tabs, pages that grow as they are scrolled, PDFs, maps, shopping, video, documents, contacts, tasks that carry something from one app to another, and a message to the owner's own chat. One round of the 156 tasks it had at v0.1.28: 153 done, in 3,036 s (19 s per task), 913 model calls (5.9 per task), 65 screenshots and 10.7M input tokens. The other three stopped where they had to: an app that closes itself while debugging is on, a store that first wants the owner to agree to a privacy notice, and a login, which pua-android leaves to the owner because it does not type passwords. Nine tool calls failed on the way (a ref gone stale after a page change, a label that was not there) and the agent recovered from each. The six tasks above took 70 s and 23 model calls in that round. The 140 tasks that were also in the round at v0.1.24 went from 2,805 s and 71 screenshots to 2,684 s and 57.

Each batch of new tasks is run, read and fixed before the next. The ten added after that round showed three things, fixed in v0.1.30: one text of several paragraphs was listed as its first 500 characters with no way to read the rest, a ref moved to another row when a list redrew its rows in other views, and nothing told the agent that it had reached the end of a long page. The task on a page that grows as it is scrolled went from 127 s, 24 model calls and 13 screenshots to 23 s, 4 calls and none, and the one that needs the end of a long page from 51 s and 11 calls to 13 s and 5. Twelve reading and list tasks run again after the fixes went from 219 s and 64 calls to 186 s and 57.

One round of all 176 tasks through Codex (gpt-6.2-sol, high effort) with the build after v0.1.30: 173 done, in 5,416 s (31 s per task), 1,329 model calls (7.6 per task), 981 tool calls, 89 screenshots, 27.9M input tokens of which 23.6M were cached. The three that stopped are the three that stop with Claude Code. Nine tool calls failed and were recovered from. The latest Claude Code run of each of the same tasks adds up to 3,383 s, 1,017 model calls, 884 tool calls and 78 screenshots. Codex writes a line of its own before the first tool call and after the last, each a model call, which is most of the difference in calls. Where it took much longer on a task, it had typed an address into the browser's bar where `open` takes the address itself, or scrolled a sheet in Google Maps whose text only a screenshot shows.

Seventeen of the tasks were run again through both agents after the instructions were reworded (`open` takes an address directly): Codex went from 525 s and 106 model calls to 449 s and 102, Claude Code stayed where it was (210 s and 59 calls, then 217 s and 60).

One round of all 176 tasks through Claude Code with the build that became v0.1.34, on 12 December 2026: 173 done, in 3,077 s (17 s per task), 948 model calls (5.4 per task), 797 tool calls, 383 screenshots and 12.8M input tokens. The same three stopped. Nine tool calls failed and were recovered from. None was one of the new refusals (a ref whose row has gone, a label that several elements have), so those cost nothing in ordinary use. Nothing was left on the phone at the end. The round was cut off once, after 170 tasks, when another program on the computer killed the harness in the middle of a task. The phone cleaned up by itself, and the last six tasks ran an hour later.

What the round did show was a cost: $20.58, against $17.00 for the latest earlier run of each task, although it was 9% faster. Since v0.1.33 an action can answer with a screenshot, and the agent asked for one on half of its actions, on calendars and documents too. The instructions now say when the text is enough. Fifteen tasks, most of them the ones with the most added screenshots, went from 451 s, 114 screenshots and $3.87 to 395 s, 42 and $2.70. Eight more that were picked because some need an image and some do not still got it where they need it. With those 23 counted by their second run, the set takes 3,017 s, 933 model calls, 784 tool calls and 300 screenshots.

On the night of 10 to 11 December 2026 the six tasks were run through seven tools with both agents (`compare.sh`): mobile-mcp, agent-device, Android-MCP, android-pilot, Appium MCP, Maestro and pua-android. All 84 runs finished their task. The tables are in [docs/benchmark.md](../docs/benchmark.md). A first attempt that night is not kept: a cleanup command ended itself before it stopped Maestro's driver, so every tool after it could not read the screen, and the cleanup could not remove a test alarm. `free-automation.sh` has the fix, and `compare.sh` now stops when the Clock app cannot be read or the test alarm is still there after a tool's cleanup. Earlier lines hold a Codex run with mobile-mcp (310 s, 69 model calls) from 9 December.

`calendar-check.sh` and `batch.sh` are given the id of the newest calendar event on the maintainer's phone as a baseline (1324). On another phone, pass your own: events with a higher id and the task's title are the ones removed.

## Settle thresholds

`settle.mjs` compares the phone-side server's settle thresholds on a fixed script of twelve actions on the agent screen. It calls the server through `bin/pua-android rpc <method> '<json params>'`, which prints the server's raw JSON result, and reports wall time per call, the settle time the server reports, and how often an answer was stale (different from the screen read again 1.5 s later).

```sh
node settle.mjs
```
