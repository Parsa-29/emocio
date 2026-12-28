# API reference

Emocio provides a local MCP server over standard input and output inside Linux. There is no public HTTP API in this preview. You can use an agent without enabling this integration.

## Enable a project grant

Start with a disposable project. Check the selected directory, tools and clients before granting access.

```sh
emocio use starter
emocio where
emocio mcp status
emocio mcp enable
```

The last command previews access. If the scope is correct, confirm and test the grant.

```sh
emocio mcp enable --confirm
emocio mcp probe
```

The probe starts a child process, initializes MCP, lists tools and calls `device_status`. It does not send a model request.

## Connect a client

The server command is `emocio mcp serve`. A local stdio client can launch it with this configuration inside the guest.

```json
{
  "mcpServers": {
    "emocio": {
      "command": "emocio",
      "args": ["mcp", "serve"]
    }
  }
}
```

Use [MCP 2025-06-18](https://modelcontextprotocol.io/specification/2025-06-18/basic/lifecycle) with newline-delimited JSON-RPC, up to 64 KiB per line. Tools take an empty arguments object.

## Tools

- `device_status` returns the local guest, selected project and demo permission.
- `list_projects` returns only the selected project.
- `task_status` checks for a demo marker. It cannot track Claude Code or Codex sessions.
- `git_diff` counts modified, deleted and skipped entries against the Git index. It omits filenames, contents, staged changes and untracked files.
- `run_task` requires a separate demo grant. Preview `emocio mcp enable --demo` before confirming with `emocio mcp enable --demo --confirm`. It only creates `MCP-TEST.txt` once. It cannot execute arbitrary commands or invoke a model.

## Revoke access

Run `emocio mcp disable`. A subsequent `emocio mcp probe` should fail. The marker remains. Restart the interactive agent after changing permissions. Switching projects or stopping Linux invalidates the previous grant.

New `emocio run claude` sessions use strict MCP configuration while enabled, which suppresses other MCP servers. Codex can load additional trusted settings. The grant limits these tools only. Shell access and native Remote Control are separate.
