# Emocio local MCP

Use this on one isolated guest with a disposable project. The trusted terminal operator grants access to the selected project. There is no network listener, separate remote pairing service, OAuth or model request. The terminal's existing pairing and access rules still apply. Use trusted software only in the guest. A process already running as root or `acproject` can manage the grant, and the agents retain their normal shell and filesystem permissions outside MCP.

## Read-only smoke test

With the synthetic `shop` project available, run in the Linux terminal.

```sh
emocio use shop
emocio mcp status
emocio mcp enable
emocio mcp enable --confirm
emocio mcp probe
emocio mcp disable
emocio mcp probe
```

Review the project, tools and clients in the preview before confirming. The first probe starts a real stdio child, initializes MCP, verifies `tools/list` and calls `device_status`. The final probe must exit unsuccessfully. `emocio mcp serve` exposes the same newline-delimited JSON-RPC interface to a local client. Use the [MCP lifecycle](https://modelcontextprotocol.io/specification/2025-06-18/basic/lifecycle) and protocol version `2025-06-18`. Requests are limited to 64 KiB per line. Tools accept empty arguments only.

| Tool | Result |
| --- | --- |
| `device_status` | Local guest, selected project and demo permission |
| `list_projects` | Only the selected project |
| `task_status` | Presence of an exact demo marker, independent of any provider session |
| `git_diff` | Modified, deleted and skipped counts against the [Git index](https://git-scm.com/docs/gitformat-index). No filenames, patches, file contents or Git subprocesses |
| `run_task` | Only with `emocio mcp enable --demo --confirm`. Exclusively creates `MCP-TEST.txt` containing `Emocio MCP demo` and a newline. Existing files and links are refused. Disable leaves this test file in place. |

The diff compares raw bytes with a regular SHA-1 v2 index up to 1 MiB and 4,096 entries. It skips hidden paths, conflicted or nonregular entries, files over 1 MiB and files beyond a total read budget of 16 MiB. It omits staged changes, untracked files, permission changes and Git filters. Missing indexes, linked worktrees and unsupported index formats return an error. No tool executes a project command.

## Client selection and revocation

While enabled, new interactive `emocio run claude` sessions receive [Claude CLI](https://code.claude.com/docs/en/cli-reference) `--strict-mcp-config --mcp-config` with inline JSON. This suppresses independently configured MCP servers in that session. New `emocio run codex` sessions receive a [Codex CLI](https://developers.openai.com/codex/cli/reference) override for [mcp_servers.emocio](https://developers.openai.com/codex/mcp). Codex can also load other trusted settings. Use a clean project and isolated profiles. The wrapper leaves both ephemeral homes unchanged and does not add any login, pairing, remote-control or auto-approval flags. Imported [harness templates](../harness/README.md) stay disabled.

The grant lives in `/run/acmcp` on tmpfs. Changing project selection, replacing the directory, disabling, re-enabling or stopping Linux invalidates previous grants. Existing servers check access at the next request. Revocation does not undo work already started. Restart the interactive CLI after changing access. Disabling this server has no effect on official Remote Control sessions.

## Host checks

```sh
python3 -I -B -m unittest discover -s tools/emocio-mcp -v
python3 -I -B -m tabnanny tools/emocio-mcp
```

The suite uses real stdio subprocesses, disposable copies with redirected guest paths, simulated Unix account names and CLI stubs. Actual Linux users, client versions, enrollment and live provider access require separate verification.
