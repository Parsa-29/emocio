# Emocio · P0–P2 work plan

**Goal** — Keep a project available on Android after disconnecting the Mac. Let the user control work from Claude or ChatGPT and bring changes back. The checklist below defines acceptance criteria against the baseline at 65f61ab.

**Environment** — Use Emocio_API_36, an isolated test app and a synthetic shop project. Leave the private disk, Claude vault, relay identity and other devices untouched. Android paths are relative to `app/src/main/java/dev/emocio`. Start each step with a failing test. Finish by rerunning it and checking related behavior.

## P0 · First launch and official clients

- [ ] **1. One-tap setup.** In `MainActivity.kt`, `LocalRuntime.kt`, `RuntimeFiles.kt` and `lab/linux/terminal.sh`, prepare disks on a clean install, check the CLIs and guide users to their first project. Preserve data across repeated taps and disconnections. Test low storage, Stop and restart. Keep sign-in separate.
- [ ] **2. Claude Code.** In `TerminalActivity.kt`, `lab/linux/agent-session` and `lab/linux/test_remote.py`, verify installation, sign-in and interactive `remote-control` in the same project. Open the session from the Claude client while the emulator display is off. With approval for a live test, request only the creation of `CLAUDE-TEST.txt` with a synthetic marker. Compare the file on Android and verify Stop.
- [ ] **3. Codex.** In the same files, add separate start, pair and stop actions. Check bundled CLI support first. Test foreground mode and manual pairing separately. Keep temporary codes out of history, logs and screenshots. For a live test, use ChatGPT to create `CODEX-TEST.txt` on this exact host and verify it on the emulator. Never retry a failed task automatically.
- [ ] **4. Migration.** In `tools/migration/cli.py`, `tools/sealed/client.js` and `lab/linux/terminal.py`, combine a project inventory, an exclusions report, verification and creation of a fresh copy. Compare SHA-256 digests, subdirectories and current Git changes. Request damaged chunks again after interruption. Never run unknown project code.
- [ ] **5. Skills and MCP.** In `tools/harness/migrate.py` and `lab/linux/emocio`, list transferable text and incompatible servers. Review changes first, then check both Linux users' permissions. Verify `tools/list`, one read operation and disconnection only on an explicitly selected test MCP server. Sign in to each live service separately. Exclude cookies, tokens and `.env` values.
- [ ] **6. Continuous operation.** In `RuntimeService.kt`, `AlwaysOnPolicy.kt` and `AutoRelay.kt`, test screen off, network loss and recovery, first unlock and Stop. Prevent duplicate tasks. Distinguish an existing shell, a new VM and a provider session. Measure availability, disconnects and RAM during a sustained run. A short test cannot establish 24-hour reliability.

## P1 · Development environment

- [ ] **7. Two-way sync.** In `tools/migration/cli.py`, `tools/sealed/client.js` and `lab/linux/terminal.py`, use shared baseline hashes for approved project files. Test changes in both directions. Check conflicts, deletion, disconnection and repeated sync separately. Keep both versions when conflicts occur.
- [ ] **8. Docker.** In `lab/linux/session.sh`, `lab/linux/emocio` and `lab/linux/test_toolchain.py`, use the existing isolated engine to check the selected test project. Verify ARM64 support, the available image, time limits and memory limits. Keep the privileged Docker socket out of the terminal. Evaluate a successful container run and Compose separately. The baseline `packages.lock` excludes Compose.
- [ ] **9. Sign-in persistence.** In `ClaudeVault.kt`, `ClaudeChannel.kt` and `lab/linux/claude_sync.py`, keep persistence off by default. Use synthetic data to test isolated profiles, clean restart, interrupted writes, damaged records and logout. Verify provider revocation and local deletion independently.

## P2 • Emocio MCP

- [ ] **10. Local MCP.** In `tools/emocio-mcp/` and its tests, start with a stdio client, one paired test device and the `device_status`, `list_projects`, `task_status` and `git_diff` operations. Restrict each task to the selected project and authorized action. End access when the session is revoked. Never expose a public port or an unrestricted shell. Official Remote Control must work independently.

## Verification

```sh
./gradlew --offline -PremoteLab :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -B -m unittest discover -s lab/linux
python3 -I -B lab/test_verify.py
python3 -B -m unittest discover -s tools/migration
python3 -B -m unittest discover -s tools/harness
python3 -B -m unittest discover -s tools -p test_check_apk.py
node --test tools/*.test.mjs tools/web/client.test.mjs tools/sealed/*.test.mjs app/src/test/js/terminal.test.js
tools/sealed-browser.command --check
```

Before UI tests, check the AVD name and the separate `.uitest` package. Run Gradle's `connectedDebugAndroidTest` in isolated mode only on Emocio_API_36. All local tests must pass before the single account-backed test.

**Baseline results** — 128 JVM, 185 Python and 104 JavaScript tests passed. Lint reported zero errors and one existing warning. These results exclude the new UI and any live task.

**Official references** — [Codex CLI](https://developers.openai.com/codex/cli/reference) and [Claude Code Remote Control](https://code.claude.com/docs/en/remote-control).
