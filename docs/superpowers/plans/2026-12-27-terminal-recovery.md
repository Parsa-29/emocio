# Linux terminal recovery

1. Test the eligibility and lifetime retry budget in RuntimePolicy. Keep control on the main thread.
2. In LocalRuntime, wait for the child and transports to close before retrying a previously ready terminal. Keep the foreground service active. Require the same disk. Stop cancels the timer. Never restore a PTY, web grant or model command.
3. Use only the isolated instrumentation package on Emocio_API_36 for fault injection. Check process replacement, exactly one synced marker, Stop and a normal restart. Run unit tests, build, lint and the guest suites. Update the primary app in place only after success.
4. Run a separate synthetic Claude Native Remote task while asleep. Report it separately from recovery. No retries of the task.

## Behavior and emulator evidence

Recovery requires a previously ready terminal, a live Android service and the original disk (device, inode, size). The waits are 3 s and 10 s per explicit start. Each boot must reach READY to be eligible again. A missing disk, failure before READY, guest-reported shutdown failure, clean exit or Stop ends recovery. Stop during a delay goes straight to STOPPED. Recovery is local only. A fresh shell replaces the old processes. Reopen the terminal and reauthorize remote access as necessary. Always-on is disabled on VM exit as before. Only synced writes are expected to persist.

Build the isolated debug and instrumentation APKs with -PisolatedChecks. Verify the target AVD name and package IDs, install the two .uitest packages and run the opt-in test with the display asleep.

    adb -s emulator-5580 shell am instrument -w -e terminalRecovery yes -e class dev.emocio.TerminalRecoveryAndroidTest dev.emocio.uitest.test/androidx.test.runner.AndroidJUnitRunner

Two runs on Emocio_API_36 (2026-12-27) passed. From force-killing the isolated child to observing READY with a new child, the times were 359662 ms and 29747 ms. Startup file preparation alone took 219231 ms and 5877 ms. Each run checked a single synced shell write, a normal shutdown and manual restart, and cancellation during a second injected failure. Android stayed asleep with unchanged last wake and system_server. This does not demonstrate Android process-death recovery, physical-device performance or continuation of a running Claude task.
