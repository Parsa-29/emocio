# Emocio · Five-phase work plan

**Goal** — Transfer a selected project from a Mac, run an agent in Linux on Android, control it from a familiar client and safely bring changes back. The provider runs the model. Files, tools and commands stay on the device.

**Baseline** — `feature/always-on` at `b4ee666`. Test on Emocio_API_36 without touching the main app's data. Use a sample project, disposable profiles and synthetic keys for automated tests. A task on a live account requires separate approval and runs only once.

**Method** — For each item, reproduce the expected failure, make the smallest change and rerun the same test. Check related tests and exercise the real UI or PTY when needed. Fix the cause of any failure. While waiting for an external account or phone, continue with independent work. The checkboxes define acceptance criteria. Use test reports as evidence of completion.

## 1. Remote control for agents · AC-01–08

Files — `lab/linux/{init,image.py,terminal.sh,terminal.py,tunnel.py,emocio}`, `app/src/main/java/dev/emocio/{TerminalActivity,DestinationPolicy}.kt`, `lab/linux/test_remote.py`, `app/src/androidTest/java/dev/emocio/AgentRemoteAndroidTest.kt`.

- [ ] **01. Verify Codex.** Check the package version and hash. In the ARM64 terminal started by the app, check the CLI version, `remote-control --help` and the availability of start, pair and stop commands. An unauthenticated user must be unable to start an active remote session.
- [ ] **02. Verify Claude.** Detect whether the CLI is installed and show the installation path. Check `remote-control --help` for the installed version and report missing authentication separately.
- [ ] **03. Connect to ChatGPT.** Pair a user-authorized session with a temporary code. Select the host in ChatGPT and verify a unique test file on the device. Stop must block new connections.
- [ ] **04. Control from Claude.** With user approval, enable Remote Control and launch one test task from the phone. Compare the diff and test result. Keep authorization codes out of logs and artifacts.
- [ ] **05. Shared project.** Both CLIs can see the same test checkout. Keep the old Codex disk and credentials unmounted in the terminal. Separate the agents' environments and permissions. Use separate worktrees for concurrent changes.
- [ ] **06. Controls.** Let users select, start, stop and cancel an agent from Android. Require confirmation before sending commands to the current shell.
- [ ] **07. Status.** Distinguish missing installation, sign-in required, waiting to connect, connected, disconnected and error states. Show success only after provider confirmation.
- [ ] **08. Recovery.** Reconnect when internet access returns without replaying commands. A manual Stop or revoked permission prevents automatic reconnection. Test each provider separately.

**Acceptance** — Check CLI availability, authentication, host visibility and completion of a model task separately. Verify independent Stop behavior for each provider.

## 2. Projects and Linux tools · AC-09–17

Files — `lab/linux/{emocio,terminal.sh,test_projects.py,test_toolchain.py}`, `app/src/main/java/dev/emocio/{TerminalActivity,DestinationPolicy,RuntimeFiles}.kt`.

- [ ] **09. Project list.** Create and open a project, show the active project and reopen it after a Linux restart. Reject absolute paths and directory traversal.
- [ ] **10. Git import.** Support HTTPS clones and local copies. Simulate private repository access in tests. Keep tokens out of URLs and history.
- [ ] **11. Toolchains.** Detect Node.js, Python, Go and Rust requirements. Install only on request. Report the version or the specific blocker.
- [ ] **12. Package managers.** Detect npm, pnpm, Bun and uv. Report incompatible versions or architectures. Never silently switch package managers.
- [ ] **13. Docker Compose.** Check Compose and daemon availability, image architecture constraints, host mounts and ports. In an approved environment, record configuration validation and a trial run separately.
- [ ] **14. Dependencies.** Use manifests and lockfiles to display the installation plan. Ask the user to choose when multiple lockfiles make the choice ambiguous. Run no project code during detection.
- [ ] **15. Network.** Allow exact HTTPS destinations per project. Apply the same port, domain and destination checks on Android and in the guest. Test a blocked internal address and a lookalike domain.
- [ ] **16. Storage.** Show actual free space on Android and in the guest, the package list and estimated space requirements. Stop before overwriting data if space is insufficient.
- [ ] **17. Git workflow.** Test branching, diffs, a local commit and rollback on an isolated copy. Preserve existing uncommitted changes. Do not push.

**Acceptance** — Open, edit and verify a project. Stop Linux and reopen the project. Check the exact file bytes and Git HEAD against the expected values.

## 3. Migration from a Mac · AC-18–27

Files — `tools/migration/{cli.py,test_cli.py,README.md}`, `tools/sealed/{client.js,client.test.mjs,index.html}`, `lab/linux/{emocio,test_import.py}`. Use the existing encrypted connection or the standard library for transfers. No new cryptographic protocol is planned.

- [ ] **18. Desktop CLI.** Support scan, plan, export, verify and import. Default to read-only inspection. Write each archive to a new path.
- [ ] **19. QR pairing.** Pair the computer and Android device once. Reject expired, invalid or reused QR codes. Require separate confirmation of the specific project on the receiving device.
- [ ] **20. Discovery.** Find Git projects under a user-selected directory. Skip symlinks, caches and excluded folders.
- [ ] **21. Preflight report.** Show file sizes, ARM64 or Linux incompatibilities, packages to reinstall, excluded content and required sign-ins.
- [ ] **22. Transfer.** Validate integrity, paths, duplicate names and size limits on the receiver. Create a new checkout atomically and reject modified bundles.
- [ ] **23. Git state.** Snapshot selected files by default. Include history and branches only after separate review. In a test repository, compare staged, unstaged, deleted and selected untracked files.
- [ ] **24. Environment variables.** Report variable names only. Exclude `.env` files, credentials and browser profiles from the main archive. Use only synthetic values to test saving, restoring and deleting a separate encrypted vault.
- [ ] **25. Restore.** Run approved installation steps in a fresh Linux checkout. Leave Mac `node_modules`, virtual environments and binaries behind.
- [ ] **26. Validation.** Build and test only the approved demo, with visible error reports. Importing an unfamiliar repository must never run code automatically.
- [ ] **27. Resume.** Interrupt a transfer midway. Recognize the same bundle, skip verified chunks, request damaged chunks again and produce one final copy.

**Acceptance** — Take the demo project from Mac to Linux and back. Verify that only intended files changed and the synthetic secret appears in neither the report nor the archive.

## 4. AI tools and instructions · AC-28–35

Files — `tools/harness/{migrate.py,test_migrate.py,README.md}`, `tools/migration/cli.py`. Read only the selected folder. Never scan an entire profile automatically. Use synthetic test data.

- [ ] **28. Discovery.** List selected Claude and Codex configurations. Report formatting errors without printing file contents.
- [ ] **29. Skills.** Transfer `SKILL.md` and selected resources. Report name conflicts and preserve the existing version.
- [ ] **30. MCP.** Classify local, remote and macOS-dependent servers. Create disabled templates and review directories, arguments and URLs.
- [ ] **31. Authentication.** Sign in, test the connection and revoke access separately for each integration. Exclude cookies and shared account tokens from transfers.
- [ ] **32. Instructions.** Preserve the hierarchy and content of `AGENTS.md` and `CLAUDE.md` files. Show differences before import.
- [ ] **33. Hooks and commands.** Keep unfamiliar actions disabled pending review. Verify that the test script never runs during import.
- [ ] **34. Subagents and memory.** Transfer selected text descriptions. Exclude full chat histories, accounts and temporary data.
- [ ] **35. Two-way sync.** Compare changes against a shared baseline. Apply one-sided changes after confirmation. Test conflicting edits, unchanged files and deletion separately.

**Acceptance** — Preview and import two synthetic profiles. Repeat the import with no changes and safely handle a deliberate conflict.

## 5. Preparation for physical Android devices · AC-36–43

Files — `app/build.gradle`, `lab/linux/package_runtime.py`, `app/src/main/java/dev/emocio/{DeviceCheck,DeviceReport,LocalRuntime,MainActivity,RuntimeFiles,DirectTerminal}.kt`, `app/src/test/java/dev/emocio/DeviceCheckTest.kt`, `tools/check-apk.py`.

- [ ] **36. ARM64.** Use a separate build and application ID for physical testing. Check ARM64 support, ABI, OS and required files before startup. Exclude test keys and AVD network addresses.
- [ ] **37. Android versions.** Check SDK bounds, foreground service requirements and notification permissions. Separate test results from assumptions. Keep diagnostics available on unfamiliar devices.
- [ ] **38. 4 KB and 16 KB pages.** Rebuild both NDK binaries. Check LOAD segment alignment for every ELF file in the APK. Test actual startup in a 16 KB environment separately.
- [ ] **39. Resources.** Set limits based on available RAM and CPU. Explain why startup stops when memory is low. Check the selected allocation inside the guest.
- [ ] **40. Free space.** Estimate first-install space and additional upgrade space separately. Protect the existing workspace disk.
- [ ] **41. Benchmark.** Measure actual startup, PTY, a Git operation and a sample calculation. Display the environment type and measurement time. Exclude emulator results from phone rankings.
- [ ] **42. Battery and heat.** Show charging state, battery temperature and Android thermal status. Mark unavailable sensors as unknown. A short test cannot establish long-term stability.
- [ ] **43. APK.** Prepare an isolated diagnostic APK, its hash, installation instructions and a first-launch checklist. Once a physical phone is available, install on the user-selected device, boot Linux, turn the screen off and test Stop.

**Acceptance** — The full emulator suite passes. Start physical device testing with diagnostics, then use a synthetic project. Withhold compatibility claims until the device has been tested.

## Additional ideas and acceptance criteria

1. **Project handoff** — After AC-23/27/35, reopen the branch, files and task summary on the Mac. Moving a running process is a separate problem.
2. **IDE connection** — Open only the selected project in an authorized client. Closing the connection ends access.
3. **Live preview** — Use a separate origin for one project and a limited time. Keep other services on the private network inaccessible.
4. **Agent inbox** — Each approval works once. Rejected or expired requests run nothing.
5. **Scheduling** — Support time zones, limits, run history and cancellation. Run the first test locally without a model.
6. **Parallel agents** — Use separate worktrees, limit RAM and surface conflicts. Stopping one agent leaves the other running.
7. **Multiple phones** — Use two test hosts, assign one owner to each task and skip disconnected hosts.
8. **Recovery points** — Restore the original bytes after a simulated failure while preserving intermediate changes.
9. **Can my phone run AI agents?** — Use AC-41/42 to generate a device report. Share data publicly only with explicit consent.

## Verification commands

```sh
./gradlew --offline :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -I -B lab/test_verify.py -v
python3 -B -m unittest discover -s lab/linux
node --test tools/*.test.mjs tools/web/client.test.mjs tools/sealed/*.test.mjs app/src/test/js/terminal.test.js
```

Run isolated tests only after confirming that Emocio_API_36 is the sole target and Linux in the main app has stopped.

```sh
./gradlew --offline -PisolatedChecks -PremoteLab :app:connectedDebugAndroidTest
tools/check-sample.sh emulator-5580
```

## Baseline measurements and sources

Before the changes, the API 36 ARM64 emulator used 4096-byte pages and had 2.0 GiB free on `/data`. Linux in the main app was stopped. The local Codex 0.180.0 archive matched the hash in `packages.lock`. Of the 54 ARM64 libraries in the APK, `liblaunch.so` and `libandroidhost.so` required alignment fixes. The baseline build succeeded. Tests passed across all four suites with 120 JVM, 130 Linux, 6 verifier and 100 JavaScript tests. Lint reported one `AppBundleLocaleChanges` warning.

- [Codex Remote Control](https://learn.chatgpt.com/docs/cli/reference)
- [Claude Code Remote Control](https://code.claude.com/docs/en/remote-control)
- [Android 16 KB page size support](https://developer.android.com/guide/practices/page-sizes)
