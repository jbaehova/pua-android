// Two MCP clients on one phone: when the first ends, the second keeps the agent screen and its refs.
// Usage: node two-clients.mjs   (prints "kept" or what went wrong; used by smoke.sh)
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const bin = join(dirname(fileURLToPath(import.meta.url)), "..", "bin", "pua-android");
const connect = async () => {
  const c = new Client({ name: "pua-smoke", version: "0.0.0" });
  await c.connect(new StdioClientTransport({ command: bin, args: ["mcp"], stderr: "ignore" }));
  return c;
};
const text = (r) => r.content.filter((c) => c.type === "text").map((c) => c.text).join("\n");

const first = await connect();
const second = await connect();
const opened = text(await second.callTool({ name: "open", arguments: { app: "Calculator" } }));
const five = /(@e\d+) button "5"/.exec(opened)?.[1];
await first.callTool({ name: "observe", arguments: {} });
await first.close();
// The first client's exit is what used to stop the server. Give it the time that took.
await new Promise((r) => setTimeout(r, 1500));
const after = five ? text(await second.callTool({ name: "act", arguments: { ref: five, action: "tap" } })) : "no button 5 in: " + opened.slice(0, 200);
await second.close();
console.log(/Did tap/.test(after) && !/reconnected|restarted/i.test(after) ? "kept" : `lost: ${after.slice(0, 300)}`);
