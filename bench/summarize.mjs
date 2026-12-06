// Prints a Markdown table of results/runs.jsonl: one row per run, then per-tool totals.
// Usage: node summarize.mjs [--since ISO-timestamp]
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const i = process.argv.indexOf("--since");
const since = i > 0 ? process.argv[i + 1] : "";
const runs = readFileSync(join(here, "results", "runs.jsonl"), "utf8")
  .split("\n")
  .filter(Boolean)
  .map((l) => JSON.parse(l))
  .filter((r) => r.at >= since);

const tokens = (u) => (u ? u.input_tokens + u.cache_creation_input_tokens + u.cache_read_input_tokens : 0);
const k = (n) => (n >= 1000 ? `${(n / 1000).toFixed(1)}k` : String(n));
const s = (ms) => (ms / 1000).toFixed(0);

console.log("| Tool | Task | Wall s | API s | Model calls | Tool calls | Tool text chars | Images | Input tokens | Output tokens | Cost USD |");
console.log("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |");
for (const r of runs) {
  console.log(`| ${r.tool} | ${r.task} | ${s(r.wallMs)} | ${s(r.apiMs ?? 0)} | ${r.modelCalls} | ${r.toolCalls} | ${k(r.toolResultTextChars)} | ${r.toolResultImages} | ${k(tokens(r.usage))} | ${k(r.usage?.output_tokens ?? 0)} | ${(r.costUsd ?? 0).toFixed(2)} |`);
}

console.log("\n| Tool | Runs | Median wall s | Total model calls | Total tool calls | Tool text chars per call | Total input tokens | Total cost USD |");
console.log("| --- | --- | --- | --- | --- | --- | --- | --- |");
const byTool = {};
for (const r of runs) (byTool[r.tool] ??= []).push(r);
for (const [tool, rs] of Object.entries(byTool)) {
  const walls = rs.map((r) => r.wallMs).sort((a, b) => a - b);
  const median = walls[Math.floor(walls.length / 2)];
  const sum = (f) => rs.reduce((a, r) => a + f(r), 0);
  const calls = sum((r) => r.toolCalls);
  console.log(`| ${tool} | ${rs.length} | ${s(median)} | ${sum((r) => r.modelCalls)} | ${calls} | ${k(Math.round(sum((r) => r.toolResultTextChars) / Math.max(calls, 1)))} | ${k(sum((r) => tokens(r.usage)))} | ${sum((r) => r.costUsd ?? 0).toFixed(2)} |`);
}
