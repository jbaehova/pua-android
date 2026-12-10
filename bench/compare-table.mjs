// Prints Markdown tables that compare tools on the same tasks: totals per tool, then wall time per task.
// It takes the latest run of each tool, agent and task at or after --since, so a task that was run again counts once.
// Usage: node compare-table.mjs --since 2026-12-10T13:00 [--agent claude|codex] [--tasks T6-calculator,T2-timer]
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const opt = (name, def) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : def;
};
const since = opt("since", "");
const agent = opt("agent", "claude");
const only = opt("tasks", "");
const want = only ? only.split(",") : ["T6-calculator", "T3-dark-mode", "T2-timer", "T5-calendar", "T1-alarm", "T4-note"];

const latest = new Map();
for (const line of readFileSync(join(here, "results", "runs.jsonl"), "utf8").split("\n")) {
  if (!line) continue;
  const r = JSON.parse(line);
  if (r.at < since || (r.agent ?? "claude") !== agent || !want.includes(r.task)) continue;
  latest.set(`${r.tool} ${r.task}`, r);
}
const tools = [...new Set([...latest.values()].map((r) => r.tool))];
// Claude Code reports fresh, written and read input tokens apart; Codex reports one number that holds its cached ones.
const tokens = (u) => (u ? u.input_tokens + (u.cache_creation_input_tokens ?? 0) + (u.cache_read_input_tokens ?? 0) : 0);
const sum = (rs, f) => rs.reduce((a, r) => a + f(r), 0);
const rows = tools
  .map((tool) => ({ tool, rs: want.map((t) => latest.get(`${tool} ${t}`)).filter(Boolean) }))
  .sort((a, b) => sum(a.rs, (r) => r.wallMs) - sum(b.rs, (r) => r.wallMs));

console.log("| Tool | Tasks run | Wall time | Model calls | Tool calls | Screenshots | Input tokens |");
console.log("| --- | --- | --- | --- | --- | --- | --- |");
for (const { tool, rs } of rows) {
  console.log(`| ${tool} | ${rs.length} of ${want.length} | ${Math.round(sum(rs, (r) => r.wallMs) / 1000)} s | ${sum(rs, (r) => r.modelCalls)} | ${sum(rs, (r) => r.toolCalls)} | ${sum(rs, (r) => r.toolResultImages)} | ${(sum(rs, (r) => tokens(r.usage)) / 1e6).toFixed(2)}M |`);
}
console.log(`\n| Wall time per task | ${want.map((t) => t.replace(/^T\d+-/, "")).join(" | ")} |`);
console.log(`| --- | ${want.map(() => "---").join(" | ")} |`);
for (const { tool } of rows) {
  console.log(`| ${tool} | ${want.map((t) => (latest.has(`${tool} ${t}`) ? `${Math.round(latest.get(`${tool} ${t}`).wallMs / 1000)} s` : "")).join(" | ")} |`);
}
