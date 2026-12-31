# Emocio development

Use the project README for setup. Work on a feature branch, write a failing test first and keep this prototype local. Get approval for new dependencies, remote writes and pushes.

Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` and `python3 -I -B lab/test_verify.py -v`. For storage and UI changes run `./gradlew -PisolatedChecks :app:connectedDebugAndroidTest` on a dedicated emulator and exercise the UI. Validate the saved file with `tools/check-sample.sh <emulator-serial>`.

The APK uses the single fixture in `lab/checkout`. Keep the verifier outside the APK. The file content is the source of truth for recovery. Compare exact bytes before treating a change as applied. Report device checks, local sample results, host verification and actual agent support separately. Never include emulator runs in physical compatibility reports.

For terminal changes follow [docs/linux-terminal.md](docs/linux-terminal.md). Run `node --test app/src/test/js/terminal.test.js`, verify the real PTY and package persistence after Stop, and keep terminal output out of Logcat. Never attach the Codex volume in terminal mode.

For browser control use [docs/web-terminal.md](docs/web-terminal.md) and run `node --test tools/web-terminal.test.mjs tools/web/client.test.mjs`. Keep the legacy relay on loopback and the Android listener scoped to loopback and the AVD host gateway. Never log or commit pairing credentials. Run isolated UI tests with the display awake and direct browser commands separately with the screen off.

For [remote HTTPS](docs/remote-https.md) include `node --test tools/remote-gateway.test.mjs`. Use only the loopback TLS lab with the emulator. Verify the normal APK excludes the lab trust anchor. No public listener, account tasks or relay deployment during tests.

For the [sealed relay](docs/sealed-relay.md), run `node --test tools/*.test.mjs tools/web/client.test.mjs tools/sealed/*.test.mjs app/src/test/js/terminal.test.js` and verify both lab services with `tools/sealed-browser.command --check`. Keep the trusted UI independent of the relay. Never log a QR or its fragment. Test pairing, reload, expiry and revocation on the dedicated emulator only.

For Trusted Devices use only the loopback lab and a disposable Chrome profile. Verify QR consent, Linux restart, a fresh profile, active and offline revocation, and refusal on a new offer. Never record the pairing link, enrollment key or session ticket. Keep lab trust gated to `-PremoteLab`. For enrolled-device trust use the independent managed protocol and [beta 3 checks](docs/beta3-local.md) with a disposable local registry.

For Always-on use an isolated app ID, disposable profile and local relay. Check first-unlock boot without opening the activity, rejected fresh profiles, both radios off and restored while asleep, same shell and single execution, explicit Stop, disabled boot and preservation of the primary disks. Never auto-run a model task.

For [remote workflows](docs/remote-workflows.md) test the local server with `python3 -B -m unittest discover -s tools/emocio-mcp`. Keep grants explicit and project-scoped. Treat downloaded snapshots and terminal history as private. No generic Docker API or socket inside the shell.

For [Studio](docs/studio.md) include the migration, harness and APK tests listed there. Use synthetic files and isolated profiles. Never import credentials or execute unknown project files. Keep phone pilot APK checks separate from emulator runs.

For the separately approved [hosted pilot](docs/hosted-relay.md), use `-PhostedRelay` and Emocio_API_36 only. Keep lab trust out of hosted builds. Run the sealed tests, compare served assets, and exercise pairing, screen off, reload and Stop on an approved deployment. Require approval for future deploys, DNS edits and enrollment changes.

For Claude persistence test only synthetic fixtures on the private virtio port and in isolated Android tests. Never print or export the live credential. Require a clean final checkpoint before restore. For browser persistence test full Chrome exit with a disposable non-incognito lab profile, rejected access in a second profile and Stop. Keep these tests local and separate from hosted deployment.

For the optional ARM64 emulator lab, run `python3 -B -m unittest discover -s lab/linux` and follow [lab/linux/README.md](lab/linux/README.md) on Emocio_API_36 only. Keep the guest offline. A Codex handshake alone does not verify a model turn.

For the one-tap flow use the debug APK on the ARM64 Emocio_API_36 emulator. Use the unexported debug foreground service, test Home, screen off, notification Stop and the release of the idle wake lock. Benchmark using `sh tools/measure-runtime.sh emulator-5580`. Verify a fresh install on an empty target or a preserving update on an existing target, the app UID, the live Docker and Codex checks, Stop and restart. Never use a shell-launched VM or an imported summary as evidence of in-app startup. Keep guest disks and packaged binaries under ignored build directories.

For the online debug exercise see [lab/linux/APP.md](lab/linux/APP.md). Verify the same Git workspace hash and file after Stop and after Android process death. Run connected tests before sign-in. Only the user handles their device code at OpenAI. Keep auth out of logs, screenshots, backups and the project disk. Separate TLS, account state, completed model turn, saved guest commit and host verification. Never auto-submit or retry an account-backed task. For GitHub follow the same guide. Keep tokens in session memory, use test doubles for private access, preserve the primary AVD workspace and publish changes only to a reviewed local Git head.

For beta 2 setup, recovery, update and invitation checks, follow [the local validation guide](docs/beta2-local.md). Keep older signed repair catalogs available.

For the Catalog 6 workspace, follow [beta.4 local checks](docs/beta4-local.md). Run the disposable workspace test before managed recovery. Verify the guest helpers after any runtime change.

For [beta.5 local verification](docs/beta5-local.md), use the disposable Emocio_API_36 and the checkout-local journey runner. Keep the production registry and user profiles out of the rehearsal.

For thermal controls use the [beta 6 local checks](docs/beta6-local.md). Simulate heat only on the disposable Emocio AVD. Never infer battery safety from emulator tests.
