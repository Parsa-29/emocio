# Emocio 0.1.0-beta.2 local validation

This worktree targets Android versionCode 3. The APK version and runtime catalog evolve independently. See [release preparation](release-candidate.md) for the separate publication process.

## Installation and recovery

- Self-service checks the device and available resources before collecting an invitation. Keep at least 1536 MiB available. The resource card displays whole MiB around the threshold. A staged install delegates the exact incremental disk check to the installer.
- Progress uses compressed and expanded sizes, then reserves the last 15% for boot and agent checks. The time estimate covers network transfer only. An existing writable disk is excluded from the download budget.
- Retry transient transfers twice with one and three seconds of backoff. The app verifies ranges and hashes before activating the guest. A stopped process leaves an explicit resume action. The checkpoint contains only INSTALL or UPDATE. Manual Stop clears it. Never replay a command on restart.
- Keep signed catalogs 1, 2 and 3 available for repair. The beta.2 APK accepts catalog 3 or later for first installs and explicit updates. The production service advertises catalog 4. A working catalog 2 install can still boot offline. Use **Update Linux & start** to get the agent status channel and the Claude Code transfer fix. Older APKs do not request the channel.
- Agent status reports local installation, sign-in files and remote-process hints. A sign-in file can be stale. Only an explicit check can establish current provider access. Diagnostic sharing is a separate preview and Android share action.

## Updates and operations

Use **Check for updates** to query public GitHub releases, including prereleases. The app checks the asset URL, size, SHA-256, package, Android compatibility, version and certificate. Stop the runtime before opening the system installer. Only the distribution build supports installation. Android requires consent and may ask for permission to install from this source.

Reissue a device-specific invitation after revocation. A general invitation is valid only for a new identity. Expiring the digest used for claim retries leaves the device grant intact.

The workflow in [android.yml](../.github/workflows/android.yml) runs checks on pull requests. Manual runs also prepare release notes. It does not publish, sign with production keys or deploy.

## Local checks

Use an isolated ARM64 API 36 AVD. Select the serial explicitly if more than one emulator is present. Never use a personal installation as the fixture.

- Build with `-PisolatedChecks` and run the debug Android test runner for `dev.emocio.uitest`. Pass `-e saveSample true` to retain the sample for `tools/check-sample.sh <serial> dev.emocio.uitest`.
- Follow [runtime lab setup](../tools/runtime/README.md) with catalog 4 and the loopback origin. Run `InstallerUiTest`, the interrupt and resume cases, offline restart and project checks. Run `ResumeUiTest` on an idle disposable installer lab without a pending checkpoint. It verifies English and Georgian without starting a VM.
- Use `-PinstallerLabTests -PenrollmentLab` with `tools/runtime/check-enrollment.sh` to exercise a new identity, local relay authorization and offline restart. For the self-service invitation UI use the self-service lab and `InstallerUiTest` with adequate available memory. It cancels the prompt without submitting credentials.
- For a process-death test on a disposable installation, pause the local catalog response, stop the lab APK process before the VM starts and reopen it. Verify **Resume Linux update** and confirm that no runtime service starts without a tap.

## Remaining release checks

The signed beta.2 APK passed a clean install and recovery from an incomplete beta.1 setup on the ARM64 emulator against the hosted catalog 4 installer. Both agents remained installed after restarting Linux. A production upgrade with an existing project, external account access and physical-device reliability still need separate validation.

## Local results for this worktree

| Check | Observation |
| --- | --- |
| Gradle | Debug and release builds passed. Each of debug, release and installerLab ran 174 unit tests with zero failures or skips. |
| Android lint | Zero errors. Three warnings per checked variant, one AppBundleLocaleChanges and two UsableSpace. |
| Host tests | 229 Python checks, 131 Node tests and the local admin UI suite passed. |
| Android UI | The isolated Android runner reported OK (31 tests). Some opt-in scenarios use assumptions and need separate invocations. The saved sample passed all six independent checks. |
| Setup | The local server resumed Linux from byte 4194304 with HTTP 206. The first combined run exceeded the harness limit. Linux reached READY at 480.3 seconds including transfer. The harness now budgets for both phases. The runtime watchdog is unchanged. |
| Rechecks | The cached terminal test took 29.2 seconds, offline persistence 19.5 seconds and the project VM checks 32.7 seconds. A separate cold enrollment took 32.4 seconds and passed the lab relay and offline tests. These runs had different cache and host loads. |
| Recovery | A forced process stop during the catalog request left Resume Linux update visible in a new process with no active runtime. English and Georgian resume and dashboard checks passed. |
| Preflight | An AVD with 1491 MiB available showed the 1536 MiB minimum. The same lab AVD configured with 4 GiB opened the invitation prompt and cancelled without starting Linux. |
| Packaging | The SDK debug certificate rehearsal passed v2 and v3 signature checks, checksum validation and 16 KiB alignment checks on 54 ARM64 ELF files. Its reserved endpoint cannot serve a real installation. |
