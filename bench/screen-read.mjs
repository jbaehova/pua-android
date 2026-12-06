// Times one screen read per tool on the same screen, without a model in the loop.
// Usage: node screen-read.mjs <mobile-mcp|agent-device|pua> [runs] [--show]   (opens Settings on the main screen first)
// Only one UiAutomation user can exist on the phone, so run one tool at a time and stop its phone-side server after.
import { execFileSync, spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const here = dirname(fileURLToPath(import.meta.url));
const only = process.argv[2];
const runs = Number(process.argv[3] ?? 6);
const serial = execFileSync("adb", ["get-serialno"], { encoding: "utf8" }).trim();
const adb = (...a) => execFileSync("adb", a, { encoding: "utf8" });

adb("shell", "am", "start", "-W", "-a", "android.settings.SETTINGS");
await new Promise((r) => setTimeout(r, 2000));

const textOf = (res) => (res.content ?? []).filter((c) => c.type === "text").map((c) => c.text).join("\n");
const stats = (name, samples) => {
  const warm = samples.slice(1).map((s) => s.ms).sort((a, b) => a - b);
  const med = warm[Math.floor(warm.length / 2)];
  const chars = samples[samples.length - 1].chars;
  const bytes = samples[samples.length - 1].bytes;
  console.log(`${name}\tfirst=${samples[0].ms}ms\tmedian_after=${med}ms\tmin=${warm[0]}ms\tmax=${warm[warm.length - 1]}ms\tchars=${chars}\tutf8_bytes=${bytes}`);
  return { name, first: samples[0].ms, median: med, chars, bytes, sample: samples[samples.length - 1].text };
};

async function mcp(configFile, setup, call) {
  const cfg = JSON.parse(readFileSync(join(here, "mcp", configFile), "utf8"));
  const [, server] = Object.entries(cfg.mcpServers)[0];
  const client = new Client({ name: "pua-bench", version: "0.0.0" });
  await client.connect(new StdioClientTransport({ command: join(here, server.command), args: server.args, stderr: "ignore" }));
  await setup(client);
  const samples = [];
  for (let i = 0; i < runs; i++) {
    const t0 = performance.now();
    const res = await call(client);
    const ms = Math.round(performance.now() - t0);
    const text = textOf(res);
    samples.push({ ms, chars: text.length, bytes: Buffer.byteLength(text), text });
  }
  await client.close();
  return samples;
}

const results = [];

if (only === "mobile-mcp") results.push(
  stats(
    "mobile-mcp list_elements",
    await mcp(
      "mobile-mcp.json",
      async () => {},
      (c) => c.callTool({ name: "mobile_list_elements_on_screen", arguments: { device: serial } }),
    ),
  ),
);

if (only === "agent-device") results.push(
  stats(
    "agent-device snapshot",
    await mcp(
      "agent-device.json",
      async (c) => {
        await c.callTool({ name: "open", arguments: { session: "bench", platform: "android", serial, app: "com.android.settings" } });
      },
      (c) => c.callTool({ name: "snapshot", arguments: { session: "bench", forceFull: true } }),
    ),
  ),
);

// pua-android spike: one persistent process, uncached reads, host round trip through adb.
if (only === "pua") {
  const child = spawn("adb", ["shell", "CLASSPATH=/data/local/tmp/pua-spike.jar", "app_process", "/", "dev.pua.spike.Main", "serve", "--nocache"]);
  let out = "";
  child.stdout.on("data", (d) => (out += d));
  const waitFor = async (marker, from) => {
    while (out.indexOf(marker, from) < 0) await new Promise((r) => setTimeout(r, 1));
    return out.indexOf(marker, from);
  };
  await waitFor("ready", 0);
  const samples = [];
  for (let i = 0; i < runs; i++) {
    const from = out.length;
    const t0 = performance.now();
    child.stdin.write("dumpd 0\n");
    const end = await waitFor("\n--\n", from);
    const ms = Math.round(performance.now() - t0);
    const text = out.slice(from, end).split("\n").filter((l) => !l.startsWith("dump_ms")).join("\n");
    samples.push({ ms, chars: text.length, bytes: Buffer.byteLength(text), text });
  }
  child.stdin.write("quit\n");
  results.push(stats("pua spike dumpd", samples));
}

if (process.argv.includes("--show")) for (const r of results) console.log(`\n===== ${r.name}\n${r.sample.slice(0, 1500)}`);
