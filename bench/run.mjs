// Runs one baseline task through one phone tool with Claude Code headless, and records what it cost.
//
// Usage: node run.mjs <tool> <task-id> [--model opus] [--effort high]
//   tool: a file name in mcp/ without .json (mobile-mcp, agent-device)
//
// Writes the raw stream to results/raw/<tool>/<task>-<stamp>.jsonl and appends a summary line to results/runs.jsonl.
import { spawn, execFileSync } from "node:child_process";
import { mkdirSync, readFileSync, appendFileSync, createWriteStream } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const [tool, taskId] = process.argv.slice(2);
const opt = (name, def) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : def;
};
const model = opt("model", "opus");
const effort = opt("effort", "high");
const timeoutMs = Number(opt("timeout-min", "15")) * 60_000;

const { preamble, tasks } = JSON.parse(readFileSync(join(here, "tasks.json"), "utf8"));
const task = tasks.find((t) => t.id === taskId);
if (!tool || !task) {
  console.error(`usage: node run.mjs <tool> <task-id>\ntasks: ${tasks.map((t) => t.id).join(", ")}`);
  process.exit(2);
}

// With USB and Wi-Fi both connected, plain adb calls need a serial: use ANDROID_SERIAL or the USB device.
if (!process.env.ANDROID_SERIAL) {
  const usb = execFileSync("adb", ["devices", "-l"], { encoding: "utf8" }).split("\n").find((l) => / usb:/.test(l));
  if (usb) process.env.ANDROID_SERIAL = usb.split(/\s+/)[0];
}
const adb = (...args) => execFileSync("adb", args, { encoding: "utf8" }).trim();

// Tools that drive the main screen need the phone awake, unlocked and on the home screen.
// pua-android works on its own background display, so it needs neither and leaves the owner's screen alone.
const usesMainScreen = tool !== "pua-android";
const power = adb("shell", "dumpsys power | grep -m1 mWakefulness=");
const keyguard = adb("shell", "dumpsys window | grep -m1 isKeyguardShowing || true");
if (usesMainScreen && (!power.includes("Awake") || keyguard.includes("isKeyguardShowing=true"))) {
  console.error(`phone is not awake and unlocked: ${power} ${keyguard}`);
  process.exit(3);
}
if (usesMainScreen) adb("shell", "input", "keyevent", "KEYCODE_HOME");

const stamp = new Date().toISOString().replace(/[:.]/g, "-");
const rawDir = join(here, "results", "raw", tool);
mkdirSync(rawDir, { recursive: true });
const rawPath = join(rawDir, `${task.id}-${stamp}.jsonl`);
const raw = createWriteStream(rawPath);

// Watch dark mode during the run, since the dark mode task ends where it started.
const nightModes = [];
const poll = setInterval(() => {
  try {
    const v = adb("shell", "settings", "get", "secure", "ui_night_mode");
    if (nightModes[nightModes.length - 1] !== v) nightModes.push(v);
  } catch {}
}, 1000);

const args = [
  "-p", `${preamble}\n\nTask: ${task.prompt}`,
  "--model", model,
  "--effort", effort,
  "--mcp-config", join(here, "mcp", `${tool}.json`),
  "--strict-mcp-config",
  "--tools", "",
  "--allowedTools", "mcp__phone",
  "--output-format", "stream-json",
  "--verbose",
  "--no-session-persistence",
  "--setting-sources", "local",
];
const started = Date.now();
const child = spawn("claude", args, {
  cwd: here,
  // Load every MCP tool definition up front, so each tool is measured as it ships.
  env: { ...process.env, ENABLE_TOOL_SEARCH: "false" },
  stdio: ["ignore", "pipe", "pipe"],
});
const killer = setTimeout(() => child.kill("SIGTERM"), timeoutMs);

const modelCalls = new Set();
const toolCalls = [];
const toolResults = [];
let result = null;
let buf = "";
child.stdout.on("data", (chunk) => {
  raw.write(chunk);
  buf += chunk;
  let nl;
  while ((nl = buf.indexOf("\n")) >= 0) {
    const line = buf.slice(0, nl);
    buf = buf.slice(nl + 1);
    if (!line.trim()) continue;
    let ev;
    try {
      ev = JSON.parse(line);
    } catch {
      continue;
    }
    if (ev.type === "assistant") {
      modelCalls.add(ev.message.id);
      for (const c of ev.message.content ?? []) {
        if (c.type === "tool_use") toolCalls.push({ name: c.name.replace(/^mcp__phone__/, ""), at: Date.now() - started });
      }
    } else if (ev.type === "user") {
      for (const c of ev.message?.content ?? []) {
        if (c.type !== "tool_result") continue;
        const parts = Array.isArray(c.content) ? c.content : [{ type: "text", text: String(c.content ?? "") }];
        let textChars = 0;
        let images = 0;
        let imageBytes = 0;
        for (const p of parts) {
          if (p.type === "text") textChars += p.text.length;
          if (p.type === "image") {
            images++;
            imageBytes += Math.round(((p.source?.data ?? "").length * 3) / 4);
          }
        }
        toolResults.push({ textChars, images, imageBytes, isError: !!c.is_error });
      }
    } else if (ev.type === "result") {
      result = ev;
    }
  }
});
let stderr = "";
child.stderr.on("data", (d) => (stderr += d));

child.on("close", (code) => {
  clearTimeout(killer);
  clearInterval(poll);
  raw.end();
  const byTool = {};
  for (const t of toolCalls) byTool[t.name] = (byTool[t.name] ?? 0) + 1;
  const summary = {
    tool,
    task: task.id,
    model,
    effort,
    at: new Date(started).toISOString(),
    exitCode: code,
    wallMs: Date.now() - started,
    apiMs: result?.duration_api_ms ?? null,
    turns: result?.num_turns ?? null,
    modelCalls: modelCalls.size,
    toolCalls: toolCalls.length,
    toolCallsByName: byTool,
    toolResultTextChars: toolResults.reduce((a, r) => a + r.textChars, 0),
    toolResultImages: toolResults.reduce((a, r) => a + r.images, 0),
    toolResultImageBytes: toolResults.reduce((a, r) => a + r.imageBytes, 0),
    toolErrors: toolResults.filter((r) => r.isError).length,
    usage: result?.usage ?? null,
    costUsd: result?.total_cost_usd ?? null,
    nightModes,
    phoneAtStart: `${power.trim()} ${keyguard.trim()}`,
    // Tasks that read the owner's own messages keep their answer out of the committed results.
    answer: task.private
      ? "(private task, answer not stored)"
      : (result?.result ?? "").split("\n").find((l) => l.startsWith("RESULT:")) ?? (result?.result ?? "").slice(-300),
    raw: rawPath.slice(here.length + 1),
    stderr: stderr.slice(-500),
  };
  appendFileSync(join(here, "results", "runs.jsonl"), JSON.stringify(summary) + "\n");
  console.log(JSON.stringify(summary, null, 2));
});
