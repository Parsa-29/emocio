# Transfer agent instructions and skills

Use Python 3.11 or later on a local Mac or Linux host with two private project directories. Stop agents and other writers first. Use a copy of the selected project, avoid home directories and keep the stage and baseline outside both trees. The CLI never looks up a default profile, connects to a provider, installs tools or executes transferred code.

## Preview and stage

Run from the Emocio checkout. In these examples `demo-mac` and `demo-linux` are existing disposable directories. Choose new output paths for each export.

```sh
python3 -I -B tools/harness/migrate.py scan demo-mac
python3 -I -B tools/harness/migrate.py stage demo-mac reviewed-stage
python3 -I -B tools/harness/migrate.py auth reviewed-stage
```

`scan` reports relative paths, review mappings and format errors. The `portable` map identifies the selected text files. The `integrations` list flags likely macOS-only servers and gives review steps for other disabled records. Repeat `--include RELATIVE_PATH` on both scan and stage to add optional files.

| Material | Selection and handling |
| --- | --- |
| Instructions | Root and nested project `AGENTS.md` and `CLAUDE.md`, plus `.codex/AGENTS.md` and `.claude/CLAUDE.md`, keep their paths and bytes. |
| Skills | `SKILL.md` under a named skill in `.agents/skills`, `.codex/skills`, `.claude/skills` or `skills`. Select each text resource separately, for example `--include .agents/skills/demo/references/example.md`. Supported extensions are md, txt, csv, py, sh and js. |
| Subagents and memory | Select individual files under `.claude/agents/*.md`, `.codex/agents/*.toml`, `.claude/memory/*.md`, `.codex/memory/*.md` or root `MEMORY.md`. Codex agent settings are restricted to descriptive fields, model and reasoning effort. |
| MCP | Recognizes `.mcp.json`, `.claude/mcp.json`, `.claude/settings.json` and `.codex/config.toml`. Review records contain the ID, likely local, remote or macOS transport, environment variable names and fields requiring manual review. Known local launchers produce a fixed runtime category such as npm. Commands, arguments, working directories, URLs, headers and environment values stay behind. |
| Hooks and commands | Configured hooks and files under `.claude/hooks` and `.claude/commands` produce disabled records only. The scan's `review` map identifies the source. Recreate trusted actions separately after review. |

The stage contains `harness.json` mapping destinations to SHA-256 hashes and inert `payload/<hash>.txt` files. Inspect the actual text before sharing or applying. Stage limits are 255 entries and 4 MiB including metadata. The manifest and each individual file must fit within 224 KiB. Only UTF-8 files are accepted. The selection rules exclude account files, chat logs, caches and common secret patterns. Pattern matching cannot detect every secret or unsafe instruction. Imported Markdown and scripts can influence an agent when you later run it. Avoid copying a skill without reviewing its supporting files.

## Check compatibility before importing

The normal scan lists missing resources. To bundle direct Markdown links from a skill to its own `references/`, `scripts/` or `assets/`, inspect the expanded selection first.

```sh
python3 -I -B tools/harness/migrate.py scan demo-mac --with-references
python3 -I -B tools/harness/migrate.py stage demo-mac expanded-stage --with-references
python3 -I -B tools/harness/migrate.py compatibility expanded-stage
```

Only simple relative links in `SKILL.md` with supported text extensions and safe paths are recognized. This option does not follow links recursively. Missing selected files, filesystem links and suspicious contents block staging. Use `--include` for separately reviewed text resources.

After uploading the expanded stage, run `emocio harness compatibility /run/incoming` before applying the import. It verifies the stage and reports missing references, likely macOS-specific dependencies and unavailable MCP runtime tools. This is a static review. A present executable tells you nothing about package versions, authentication or network access. The host command sees host tools. Repeat the check in the guest to inspect its actual PATH. Every imported MCP entry remains disabled.

## Transfer and import

For a local trial, pass the stage through the [migration CLI](../migration/README.md). Use a private transfer channel for an actual handoff. A checksum verifies consistency and does not authenticate the sender.

```sh
python3 -I -B tools/migration/cli.py export reviewed-stage incoming --harness --plain
python3 -I -B tools/harness/migrate.py import incoming demo-linux --diff
python3 -I -B tools/harness/migrate.py import incoming demo-linux --apply APPROVAL_FROM_PREVIEW
python3 -I -B tools/harness/migrate.py check incoming demo-linux
```

Import validates the manifest and payload set before creating files. The default preview reports changes and conflicts. `--diff` additionally displays instruction contents, so keep this output private. Inspect the plan and replace the placeholder with its `approval` value. The CLI recalculates the plan before applying. A stale approval, existing different file or colliding skill directory blocks import. Identical bytes are skipped. Exit status 1 reports errors or unresolved conflicts.

`emocio-review/` is outside active configuration. `auth` lists each MCP template as requiring separate sign-in. Review the original connection details, platform support and required permissions before configuring anything. The Python `Sessions` adapter interface accepts a trusted host's login, probe and revoke operations with separate volatile handles. Automated tests exercise this interface with a synthetic provider. The CLI has no live OAuth, token transfer, provider connectivity check or automatic activation.

## Verify restored files in the guest

After applying the reviewed import and before discarding the stage, run `emocio harness check /run/incoming /projects/shop` on the synthetic project. It compares all staged bytes with their destinations. The guest launcher additionally checks the shared group, directory traversal and file read permissions, and rejects access for other users. Test actual access separately under both accounts for each relevant file, for example with a reviewed skill named `demo`.

```sh
su -s /bin/sh accodex -c 'test -r /projects/shop/.agents/skills/demo/SKILL.md'
su -s /bin/sh acclaude -c 'test -r /projects/shop/.agents/skills/demo/SKILL.md'
```

For a separate, explicit read-only MCP exercise use the [built-in Emocio stdio server](../emocio-mcp/README.md). Its launcher ignores all imported integration records.

## Sync two accessible local directories

```sh
python3 -I -B tools/harness/migrate.py sync demo-mac demo-linux shared.json --diff
python3 -I -B tools/harness/migrate.py sync demo-mac demo-linux shared.json --apply APPROVAL_FROM_PREVIEW
```

Apply the first reviewed comparison even if both sides already match. It creates a private baseline of hashes bound to these two resolved paths in this order. Include any optional resources on the first comparison and apply. Later comparisons remember these paths. Sync includes instruction files, skills and inert review records. Raw provider settings and hook sources remain outside sync. Stage them separately when they change.

A one-sided edit propagates after confirmation. Two different edits or deletion against an edit block the whole plan. Resolve the files manually and preview again. A one-sided deletion against unchanged content also needs `--allow-delete` on the approved apply command. Check that both roots are present and complete before accepting deletions. A missing baseline means a fresh merge and cannot prove any deletion.

Each file is published separately. If interrupted, inspect both sides and rerun the preview before continuing. A failed transfer can leave some files applied. The baseline advances only after the writes are verified. Keep the baseline private and avoid concurrent edits.

## Verification

```sh
python3 -I -B -m unittest discover -s tools/harness -v
python3 -I -B -m tabnanny tools/harness
```

The tests use synthetic temporary directories. They cover local file transfer, including the migration CLI's plain export. Android guest installation, live MCP access and a model turn require separate verification.
