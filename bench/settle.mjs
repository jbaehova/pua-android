// Compares settle thresholds: how long each action takes to answer, and how often its answer differs from the
// screen read again 1.5 s later (a stale answer). Runs on the agent screen only.
//
// Each call goes through "bin/pua-android rpc <method> '<json params>'", which prints the phone-side server's raw
// JSON result. The server keeps running between calls, so the thresholds set with "config" stay in effect until
// the script stops it at the end. The "ms" column is wall time of the whole CLI call (process start, connect and
// the server's work); "settled" is the settle time the server reports.
//
// Usage: node bench/settle.mjs   (after "make build" at the repository root)
import { execFileSync } from "node:child_process";
import { existsSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const bin = join(root, "bin", process.platform === "win32" ? "pua-android.exe" : "pua-android");
if (!existsSync(bin)) {
  console.error(`${bin} not found. Build the host first: make build (or go build -o bin/ ./cmd/pua-android)`);
  process.exit(1);
}

const configs = [
  { quietMs: 300, transitionQuietMs: 300, firstEventMs: 500 },
  { quietMs: 150, transitionQuietMs: 300, firstEventMs: 300 },
];

/** Calls one server method through the CLI and returns its parsed result. */
function rpc(method, params = {}) {
  const out = execFileSync(bin, ["rpc", method, JSON.stringify(params)], {
    encoding: "utf8",
    maxBuffer: 64 * 1024 * 1024,
    timeout: 60_000,
  });
  return JSON.parse(out);
}

const lines = (s) =>
  s.windows
    .filter((w) => w.type === "app")
    .flatMap((w) => w.nodes.map((n) => `${n.role}|${n.text ?? ""}|${n.desc ?? ""}|${(n.flags ?? "").replace("f", "")}`))
    .join("\n");

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function step(name, method, params) {
  const t0 = Date.now();
  const r = rpc(method, { display: "agent", ...params });
  const ms = Date.now() - t0;
  await sleep(1500);
  const later = rpc("observe", { display: r.display });
  const a = lines(r).split("\n");
  const b = lines(later).split("\n");
  const stale = a.join("\n") !== b.join("\n");
  const diff = stale ? [...a.filter((x) => !b.includes(x)).map((x) => "- " + x), ...b.filter((x) => !a.includes(x)).map((x) => "+ " + x)].slice(0, 4) : [];
  return { name, ms, settled: r.settledMs, stale, diff };
}

const scenario = async () => {
  const out = [];
  out.push(await step("open calculator", "open", { target: "Calculator" }));
  for (const l of ["Clear", "7", "Multiplication", "8", "Calculation"]) out.push(await step(`tap ${l}`, "act", { label: l, action: "tap" }));
  out.push(await step("open settings", "open", { target: "Settings" }));
  out.push(await step("scroll settings", "scroll", { direction: "down" }));
  out.push(await step("tap Display", "act", { label: "Display", action: "tap" }));
  out.push(await step("back", "key", { key: "back" }));
  out.push(await step("open display", "open", { target: "settings:display" }));
  out.push(await step("back", "key", { key: "back" }));
  return out;
};

try {
  for (const c of configs) {
    rpc("config", c);
    const rows = await scenario();
    const total = rows.reduce((a, r) => a + r.ms, 0);
    const stale = rows.filter((r) => r.stale);
    console.log(`quiet ${c.quietMs} / transition ${c.transitionQuietMs} / first ${c.firstEventMs}: total ${total} ms over ${rows.length} actions, stale ${stale.length} (${stale.map((r) => r.name).join(", ")})`);
    for (const r of rows) console.log(`   ${r.name.padEnd(18)} ${String(r.ms).padStart(5)} ms  settled ${String(r.settled).padStart(4)}${r.stale ? "  STALE " + r.diff.join(" ; ") : ""}`);
  }
} finally {
  // Stops the server, which also resets the thresholds to their defaults for the next session.
  try {
    execFileSync(bin, ["stop"], { stdio: "ignore", timeout: 30_000 });
  } catch {}
}
