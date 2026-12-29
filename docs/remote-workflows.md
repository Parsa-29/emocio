# Emocio · Remote workflows

## Manage connections

- Run `emocio health` to see which services appear to be running locally. Check the account and connection status in the provider's app as well.
- After signing in, run `emocio supervise claude` or `emocio supervise codex`. Each agent supports one session. The supervisor retries up to twice if the connection fails unexpectedly. Press Ctrl+C to stop manually. The supervisor never replays a task automatically.
- If Codex is already paired, `emocio reconnect codex` starts the connection without requesting another PIN. Check that the client lists the device. If pairing has expired, run `emocio pair codex`. Restarting the service cannot guarantee that the provider still remembers the device.


[Plan](superpowers/plans/2026-12-27-remote-workflows.md) · [Original Studio guide](studio.md) · [Phone diagnostics](phone-pilot.md)

## First boot

1. Tap **Start Linux terminal**. On a new disk, Emocio creates a `starter` project with two Python files and a local Git commit. Existing projects remain untouched.
2. Open the terminal and select **Studio**. Run `emocio where` to see the active project and `emocio tools` to list available programs. The local package includes Git, Python and Codex. Installing Claude Code separately from Studio requires internet access.
3. Review each command before sending it and wait for an empty shell prompt. Remote clients can change working files. Start with a test project.

## Official clients

**Claude Code** — Run `emocio login claude`, `emocio status claude` and `emocio remote claude`. Open the session shown by the CLI in the Claude client. Press Ctrl+C to stop. Your account and organization must allow remote control. See the [Claude Code instructions](https://code.claude.com/docs/en/remote-control).

**Codex** — Run `emocio login codex` and `emocio status codex`. Pair the device separately after signing in.

1. On the Mac, open **Settings → Connections → Control other devices → Set up** and leave **Add a device** open.
2. Run `emocio pair codex` in the emulator's active terminal. This starts a background server and requests a short-lived code. Only the active Android terminal displays it, in a protected window for up to 90 seconds. It stays out of the browser and terminal history.
3. The eight-character code may contain Latin letters and digits. Enter it exactly as shown, only in the official client's **Add a device** dialog.
4. Open **This computer** and confirm the remote device appears before selecting `/projects/starter` as your project.

Run `emocio unpair codex` to stop the background server. Check separately that the provider has removed the saved device from your account. To run in the foreground instead, use `emocio remote codex` and stop with Ctrl+C. See the [CLI reference](https://developers.openai.com/codex/cli/reference).

For either provider, verify the result by creating a uniquely named file from the official client and checking it on this exact emulator. Record command availability, sign-in, process startup and successful task completion separately. Keep sign-in and pairing codes on a private screen. Saving OAuth credentials in Studio does not guarantee that pairing survives a restart.

### Remember sign-in details

While Linux is stopped, choose whether to remember each Studio profile on the home screen. Separate Android Keystore keys protect Claude OAuth credentials and the active ChatGPT profile for Codex. The root shell and paired browser can access active credentials, so share access only with trusted devices. Use **Stop** for a final save. To sign out, run `emocio logout claude` or `emocio logout codex` and then tap **Stop**. You can delete the saved record from the home screen. Revoke access separately with the provider.

## Projects and tools

- **Mac ↔ Android** — Follow the [migration guide](../tools/migration/README.md). Upload a reviewed folder in the local browser. After receiving it, run `emocio snapshot sample.py check.py` to preview the selected files. Add `--confirm` to send them to the paired terminal. Compare the hash and save the JSON manually. The downloaded file is plaintext outside the encrypted connection. Use synthetic data only. Merging creates a new copy that you upload separately. Sync is manual.
- **Skills** — Follow the [transfer and review guide](../tools/harness/README.md). After reviewing and applying the bundle, check it with `emocio harness check /run/incoming /projects/shop`. Other MCP servers arrive as disabled definitions. Authenticate each one separately.
- **Emocio MCP** — See the [local stdio server](../tools/emocio-mcp/README.md). Preview permissions with `emocio mcp enable`, then add `--confirm` to grant them for the current project. Run `emocio mcp probe` to call a tool and `emocio mcp disable` to revoke access. Restart the interactive agent after a change. Each provider's Remote Control works independently.
- **Docker** — Run `emocio use starter`, review sample.py and check.py, then run `emocio container --confirm`. The isolated Python container receives these two files over stdin. It runs as an unprivileged user with a read-only filesystem and no network. Limits are 60 seconds, 128 MiB of memory and 32 processes. The Docker socket, project disk and private profiles stay outside the container. This workflow cannot run arbitrary Compose configurations.

## Emocio pilot results

The pilot ran on an ARM64 Android 16 emulator using only `dev.emocio.uitest` and synthetic projects and profiles. One complete `StudioLiveTest` run took 268.7 seconds, including three Linux boots.

- The test CLI failed on the first attempt. The supervisor restarted it and the second attempt succeeded. Codex startup stopped when the user was signed out.
- Tests covered creating a web project, transferring static HTML, using Git worktrees, receiving 81 files and preserving files and the active project across a Linux restart.
- Tests covered previewing and importing instructions. Two test profiles restored independently. The vault was empty after both were deleted.

With the screen off, `SleepingTunnelTest` verified local frame transfer and `TerminalRecoveryAndroidTest` deliberately stopped the test Linux instance. The terminal recovered in 83.073 seconds in this single run. The disk contained exactly one copy of the synced record. A subsequent **Stop** prevented another restart.

The last main suite run executed 22 of 25 tests and skipped three. The two scenarios above ran separately. The third, the public relay check, remained untested. Earlier runs encountered UI timeouts and one application hang (ANR). The cause remains unresolved.

To repeat the test, use a dedicated emulator where `dev.emocio.uitest` has no projects. Run the standard Android tests in the README first. Then build with `-PisolatedChecks -PliveBrowserCheck` and install only the isolated APK and its matching test APK. Verify the device serial number. Dismiss any notification permission prompt before the next UI test.

```sh
adb -s "$EMULATOR_SERIAL" shell am instrument -w -e studio yes \
  -e class dev.emocio.StudioLiveTest \
  dev.emocio.uitest.test/androidx.test.runner.AndroidJUnitRunner
```

This run excluded live provider accounts, model tasks, the public relay and a 24-hour test. Measure battery drain, overheating and background behavior separately on physical hardware.

## Additional verification

During an upgrade the app must keep the old system disk until the replacement is ready. `RuntimeFiles` skips physical writes for zero-filled blocks in the new copy. It checks the full size and SHA-256 digest and preserves a 192 MiB reserve before replacing `linux.ext4`. The initial estimate still counts the full size. With this optimization, the main app on Emocio_API_36 upgraded with 1.4 GiB free. The same conditions previously produced `NoRuntimeSpace`. The runtime was ready in 12.093 seconds on this run.

On Emocio_API_36, the separate .uitest app exercised initial setup, Git and Docker checks, MCP enablement, a stdio call and revocation, rejection of pairing while signed out, Claude installation, restart and a short screen-off test. It also restored, isolated and deleted two synthetic OAuth records. A disposable Chrome profile verified transfers in both directions, merging changes to two different files in one project, returning the result to Android and running a Python test.

To check pairing locally, run `StudioLiveTest` in a clean `.uitest` environment with `-e studio yes -e nativeProbe yes`. It checks packaging, startup, socket permissions, shutdown and delivery of a test message over a private channel. A real PIN requires separate sign-in and pairing. When updating the Linux package, keep `codex-package.json`, `bin`, `codex-resources` and `codex-path` in the same directory.

For a long run, use only a clean .uitest app on Emocio_API_36. Build with `-PisolatedChecks -PliveBrowserCheck -PremoteLab`. Check the .uitest application ID and storage. Run StudioLiveTest with `-e studio yes -e container yes -e soakSeconds 86400`. Timing starts after the second boot. Every 30 seconds the test checks the display, Linux state, shell PID and a single marker. The 24-hour test has not run. It does not measure continuous provider availability. [Always-on](sealed-relay.md#always-on) restores the local relay without replaying tasks.
