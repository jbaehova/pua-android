# Quick start

From an installed binary to an agent that uses your phone. If `pua-android` is not installed yet, start with [Install](install.md).

## Set up

One command checks the phone, adds pua-android to the agents it finds on your computer, and prints the config for any other.

```sh
pua-android setup
```

`pua-android setup --print` only shows what it would do.

## Ask your agent

> Open the calculator on my phone and work out 12 times 34.

The answer is 408, and your screen did not change while it was worked out: the calculator ran on the hidden display. `pua-android observe` shows what is on that display, and `pua-android stop` ends the session and removes it.

Something not working? `pua-android doctor` checks adb, the phone and the setup, and says how to fix what it finds.

## Add it to an agent yourself

Any agent that takes an MCP server config takes this:

```json
{
  "mcpServers": {
    "pua-android": {
      "command": "pua-android",
      "args": ["mcp"]
    }
  }
}
```

Some agents have a command for it:

```sh
claude mcp add --scope user pua-android -- pua-android mcp
codex mcp add pua-android -- pua-android mcp
```

An agent without MCP can do the same from a shell: `pua-android help` lists the commands.

An agent started from a desktop icon may not have your shell's PATH: give it the full path of the binary then. With several phones connected, pick one with `pua-android --serial ID mcp` or the `ANDROID_SERIAL` variable.

## Approvals

Agents ask you before a tool acts, and that is a good default for a phone. The three tools that only look (`observe`, `wait`, `apps`) say so, and an agent can run those without asking. How to let it act without a yes each time depends on the agent:

- **Claude Code**: choose "always allow" at the first prompt, or start it with `--allowedTools mcp__pua-android`.
- **Codex**: add `default_tools_approval_mode = "approve"` under `[mcp_servers.pua-android]` in `~/.codex/config.toml`. `codex exec` has nobody to ask, so there it needs this line.

The [limits you set](limits.md) hold either way: they are enforced on the phone, not by the agent's prompts.

Next: [Daily use](usage.md).
