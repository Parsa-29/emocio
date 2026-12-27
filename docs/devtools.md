# Development setup in the Linux guest

Open the terminal and select a project. These commands run as the project account in the active directory. The first two commands inspect local files offline.

```sh
emocio use starter
emocio dev
emocio dev verify
```

The JSON report lists files checked, tools required, missing executables, suggested commands, preserved dependency directories and blockers. Verification returns nonzero when no supported files are present, tools are missing or blockers remain. It reads up to 256 relevant top-level files of up to 2 MiB each. It checks Python syntax without executing the file, parses supported JSON and TOML, and checks other recognized source files for readable text. Run project tests separately after reviewing the source.

## Create a small project

Use a new project for each template. The generator accepts only an empty folder or one containing just Git metadata. Existing files are preserved.

```sh
emocio new site
emocio dev init web --confirm
emocio dev verify
emocio preview index.html --confirm
```

Open Preview in the paired local browser. Press Ctrl+C to stop sharing. The `python` and `node` templates create `main.py` and `main.js` respectively.

## Review dependency installation

Inspect the project, lockfiles, package sources and every suggested command before proceeding. Install missing tools individually after approval. Alpine package availability may vary. A Linux executable on PATH does not guarantee the required version or architecture.

`emocio dev restore --confirm` uses the non-root project account. Use it only in a new, trusted checkout. This is an explicit network operation. It runs npm ci with lifecycle scripts disabled for supported npm v2/v3 locks, and frozen uv sync without builds, project installation or Python downloads for supported uv locks. It skips neither step in a mixed project. If one fails, inspect the partially prepared checkout before trying again. Each manager has a five-minute timeout.

Local overrides, conflicting locks, unsupported package sources, absent tools and existing dependency folders can prevent restoration. The checks do not establish package trust. Review Go, Rust, pnpm, Bun, Yarn, Compose and other unsupported setup steps separately. The isolated Docker sample remains accessible through `emocio container --confirm`. The project account has no generic Docker socket.

See [skill and MCP compatibility](../tools/harness/README.md#check-compatibility-before-importing) before restoring project instructions.
