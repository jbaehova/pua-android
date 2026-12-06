// Lists the MCP tools of a server, with the size of their schemas. Usage: node tools.mjs <mcp-config.json>
import { readFileSync } from "node:fs";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const cfg = JSON.parse(readFileSync(process.argv[2], "utf8"));
const [name, server] = Object.entries(cfg.mcpServers)[0];
const transport = new StdioClientTransport({ command: server.command, args: server.args, env: { ...process.env, ...(server.env ?? {}) }, stderr: "ignore" });
const client = new Client({ name: "pua-bench", version: "0.0.0" });
await client.connect(transport);
const { tools } = await client.listTools();
let total = 0;
for (const t of tools) {
  const size = JSON.stringify(t).length;
  total += size;
  console.log(`${t.name}\t${size}`);
}
console.log(`# ${name}: ${tools.length} tools, ${total} chars of tool definitions`);
await client.close();
