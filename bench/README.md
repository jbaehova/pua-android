# Benchmark harness

Runs phone tasks through pua-android or another tool, with Claude Code in headless mode as the agent, and records what each run costs. `smoke.sh` checks pua-android itself against a phone without a model.

## What it measures

For each run (`run.mjs`), from Claude Code's `stream-json` output:

- wall time, API time and turns
- model calls (distinct assistant message ids) and tool calls by name
- characters of text and number of images returned by tools
- token usage and cost as reported by Claude Code
- the final `RESULT:` line

Raw streams go to `results/raw/<tool>/`. One summary line per run is appended to `results/runs.jsonl`.

## Setup

- The other tools are pinned in `package.json` and installed locally with `npm install`. MCP configs are in `mcp/`, each with one server named `phone`. `mcp/pua-android.json` runs this repository's build at `../bin/pua-android`, so run `make build` at the repository root first (or `go build -o bin/ ./cmd/pua-android`).
- pua-android runs on its own background display, so `run.mjs` skips the awake check and the Home key for it.
- Each run uses `--strict-mcp-config`, `--tools ""` (no built-in tools, so the agent can only use the phone tools), `--setting-sources local` and `ENABLE_TOOL_SEARCH=false`, so every tool definition is loaded up front as it ships.
- Model and effort default to Opus at high effort.
- For tools that drive the main screen, the phone must be awake and unlocked and each run starts with the Home key. During those runs `svc power stayon usb` keeps the screen on, and `svc power stayon false` restores it afterwards.

## Tasks

`tasks.json` holds the shared preamble and 140 tasks. T1 to T6 are the six everyday tasks in system apps that the comparison with other tools uses. The rest were added one kind at a time to find what breaks: Korean apps and maps, settings that are changed and put back, sliders, drags, pickers, web pages and forms, long pages, links from one app to another, and tasks that carry something from one app to the next. Task 4 uses Google Keep because Samsung Notes is not installed on the test phone. Tasks marked `private` have answers that hold the owner's own data or someone's name, so their answers are not stored.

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
./batch.sh agent-device T6-calculator T3-dark-mode T2-timer T5-calendar T1-alarm T4-note
./repeat.sh pua-android 3              # the six tasks, three rounds, with cleanup after each round
./cleanup.sh                           # after any run that creates an alarm, note or event
./smoke.sh                             # scripted checks through the CLI, no model: a minute and a half
node tools.mjs mcp/pua-android.json    # tool definitions and their size
node summarize.mjs                     # table of results/runs.jsonl
```

## Settle thresholds

`settle.mjs` compares the phone-side server's settle thresholds on a fixed script of twelve actions on the agent screen. It calls the server through `bin/pua-android rpc <method> '<json params>'`, which prints the server's raw JSON result, and reports wall time per call, the settle time the server reports, and how often an answer was stale (different from the screen read again 1.5 s later).

```sh
node settle.mjs
```
