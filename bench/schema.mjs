import { readFileSync } from "node:fs";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
const cfg = JSON.parse(readFileSync(process.argv[2], "utf8"));
const [, server] = Object.entries(cfg.mcpServers)[0];
const client = new Client({ name: "pua-bench", version: "0.0.0" });
await client.connect(new StdioClientTransport({ command: server.command, args: server.args, stderr: "ignore" }));
const { tools } = await client.listTools();
for (const name of process.argv.slice(3)) {
  const t = tools.find((x) => x.name === name);
  console.log(name, JSON.stringify(t?.inputSchema?.properties ?? null).slice(0, 900), "required:", JSON.stringify(t?.inputSchema?.required));
}
await client.close();
