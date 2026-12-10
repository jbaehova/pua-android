// Runs one baseline task through one phone tool with a headless agent, and records what it cost.
//
// Usage: node run.mjs <tool> <task-id> [--agent claude|codex] [--model opus] [--effort high]
//   tool: a file name in mcp/ without .json (mobile-mcp, agent-device)
//   agent: Claude Code (the default; model opus) or Codex (model gpt-6.2-sol). Either gets the phone tools and
//   nothing else: no shell, no files, no other servers.
//
// Writes the raw stream to results/raw/<tool>/<task>-<stamp>.jsonl and appends a summary line to results/runs.jsonl.
import { spawn, execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, appendFileSync, createWriteStream, writeFileSync, symlinkSync, rmSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const [tool, taskId] = process.argv.slice(2);
const opt = (name, def) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : def;
};
const agent = opt("agent", "claude");
if (agent !== "claude" && agent !== "codex") {
  console.error(`unknown agent ${agent}: claude or codex`);
  process.exit(2);
}
const model = opt("model", agent === "codex" ? "gpt-6.2-sol" : "opus");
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

const prompt = `${preamble}\n\nTask: ${task.prompt}`;
let child;
// Codex keeps its settings, sign-in and session records in one folder. The run gets a folder of its own with the
// owner's sign-in and the phone tools in it, and nothing else of theirs: no plugins, instructions or other servers.
let codexHome = null;
if (agent === "codex") {
  codexHome = mkdtempSync(join(tmpdir(), "pua-bench-codex-"));
  symlinkSync(join(process.env.CODEX_HOME ?? join(homedir(), ".codex"), "auth.json"), join(codexHome, "auth.json"));
  const server = Object.values(JSON.parse(readFileSync(join(here, "mcp", `${tool}.json`), "utf8")).mcpServers)[0];
  const command = server.command.includes("/") ? resolve(here, server.command) : server.command;
  const toml = (v) => JSON.stringify(v);
  // Without the last line Codex asks its user before every tool that is not read-only, and a run without a user
  // has nobody to ask.
  writeFileSync(
    join(codexHome, "config.toml"),
    `[mcp_servers.phone]\ncommand = ${toml(command)}\nargs = ${toml(server.args ?? [])}\n` +
      // A value such as "${ANDROID_HOME}" is taken from this process, the way Claude Code reads the same file.
      (server.env ? `env = { ${Object.entries(server.env).map(([k, v]) => `${k} = ${toml(v.replace(/\$\{(\w+)\}/g, (_, n) => process.env[n] ?? ""))}`).join(", ")} }\n` : "") +
      `default_tools_approval_mode = "approve"\n`,
  );
  const work = join(codexHome, "work");
  mkdirSync(work);
  const off = ["shell_tool", "apps", "plugins", "browser_use", "computer_use", "multi_agent", "memories", "image_generation"];
  child = spawn(
    "codex",
    ["exec", "--json", "--skip-git-repo-check", "-m", model, "-c", `model_reasoning_effort=${toml(effort)}`, "-s", "read-only",
      ...off.flatMap((f) => ["--disable", f]), prompt],
    { cwd: work, env: { ...process.env, CODEX_HOME: codexHome }, stdio: ["ignore", "pipe", "pipe"] },
  );
} else {
  const args = [
    "-p", prompt,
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
  child = spawn("claude", args, {
    cwd: here,
    // Load every MCP tool definition up front, so each tool is measured as it ships.
    env: { ...process.env, ENABLE_TOOL_SEARCH: "false" },
    stdio: ["ignore", "pipe", "pipe"],
  });
}
const started = Date.now();
const killer = setTimeout(() => child.kill("SIGTERM"), timeoutMs);

const modelCalls = new Set();
const toolCalls = [];
const toolResults = [];
let result = null;
let lastMessage = "";
let failure = "";
const otherItems = {};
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
    if (agent === "codex") {
      const item = ev.item ?? {};
      if (ev.type === "item.completed" && item.type === "mcp_tool_call") {
        toolCalls.push({ name: item.tool, at: Date.now() - started });
        let textChars = 0;
        let images = 0;
        let imageBytes = 0;
        for (const p of item.result?.content ?? []) {
          if (p.type === "text") textChars += (p.text ?? "").length;
          if (p.type === "image") {
            images++;
            imageBytes += Math.round(((p.data ?? "").length * 3) / 4);
          }
        }
        if (item.error?.message) textChars += item.error.message.length;
        toolResults.push({ textChars, images, imageBytes, isError: item.status === "failed" || !!item.result?.is_error || !!item.result?.isError });
      } else if (ev.type === "item.completed" && item.type === "agent_message") {
        lastMessage = item.text ?? "";
      } else if (ev.type === "item.completed" && item.type && item.type !== "reasoning") {
        // Anything else an agent did (a shell command, a web search) is outside what is being measured.
        otherItems[item.type] = (otherItems[item.type] ?? 0) + 1;
      } else if (ev.type === "turn.completed") {
        result = { usage: ev.usage, result: lastMessage };
      } else if (ev.type === "turn.failed" || ev.type === "error") {
        failure = JSON.stringify(ev).slice(0, 300);
      }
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
  // Codex's stream does not say where one answer of the model ends and the next begins. Its session record does:
  // it notes the tokens after each one.
  let codexCalls = null;
  if (codexHome) {
    try {
      const files = readdirSync(join(codexHome, "sessions"), { recursive: true }).filter((f) => String(f).endsWith(".jsonl"));
      codexCalls = 0;
      for (const f of files) {
        for (const l of readFileSync(join(codexHome, "sessions", String(f)), "utf8").split("\n")) {
          if (l.includes('"token_count"') && JSON.parse(l).payload?.type === "token_count") codexCalls++;
        }
      }
    } catch {}
    rmSync(codexHome, { recursive: true, force: true });
  }
  const summary = {
    tool,
    task: task.id,
    // Lines without an agent are Claude Code's: it was the only one until v0.1.30.
    ...(agent === "claude" ? {} : { agent }),
    model,
    effort,
    at: new Date(started).toISOString(),
    exitCode: code,
    wallMs: Date.now() - started,
    apiMs: result?.duration_api_ms ?? null,
    turns: result?.num_turns ?? null,
    modelCalls: codexCalls ?? modelCalls.size,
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
    ...(Object.keys(otherItems).length ? { otherItems } : {}),
    stderr: (failure + stderr.slice(-500)).slice(-800),
  };
  appendFileSync(join(here, "results", "runs.jsonl"), JSON.stringify(summary) + "\n");
  console.log(JSON.stringify(summary, null, 2));
});
