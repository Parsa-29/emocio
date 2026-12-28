# CLI reference

Run `emocio help` inside the Android Linux terminal. The Mac migration launcher uses the separate path `tools/migration/emocio` in a source checkout.

## Project commands

- `emocio list` lists projects. `emocio where` prints the active directory.
- `emocio use NAME` selects a project for commands. Run `cd` separately to move your shell.
- `emocio prepare` selects an existing active path or seeds a starter on a fresh disk.
- `emocio new NAME` creates a repository. `emocio clone OWNER/REPO` fetches a public project.
- `emocio diff` shows local changes. `emocio worktree NAME` starts a separate branch and working directory.

## Runtime and network

- `emocio tools` and `emocio space` inspect packages and storage.
- `emocio overview` reports guest resources. `emocio health` checks local service state.
- `emocio network` shows the active policy. `emocio network off` restricts new connections. `emocio network default` restores the default policy. Restart Linux to close previous connections.
- [Development tools](development.md) covers package installation and the restricted container check.

## Agents and integrations

Use `emocio status claude` or `emocio status codex` to check sign-in. Replace `status` with `login`, `run`, `remote` or `logout` for the corresponding operation. For background Codex pairing see the [Codex guide](agents/codex.md).

Use `emocio harness --help` for skills and configuration. See the [API reference](api.md) for `emocio mcp serve`, access grants and revocation.
