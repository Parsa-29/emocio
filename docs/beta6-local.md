# Beta 6 · Heat and power

The phone controls charging and the operating system's own thermal limits. Emocio can reduce its work or stop Linux. It cannot inspect battery damage, prevent a hardware failure or promise unattended operation. Follow the device manufacturer's charging guidance. Never stress a damaged or swollen battery.

## Behavior to verify

1. While the runtime or its activity is active, Android thermal callbacks and battery changes supplement the existing sampler. A rapid rise from 36 °C (at least 2 °C per minute over a 20–75 second interval) or missing primary readings favors reduced load. On physical devices a valid ten-second Android thermal forecast can request reduction at 0.80 or restriction at 0.95. The API 36 virtual HAL reports synthetic high forecasts at idle, so forecast logic is covered separately by unit tests.
2. Light status or a reported battery temperature of 38 °C caps the shell and workspace helpers together at 70 ms CPU per 100 ms. Moderate or 40 °C lowers this to 35 ms and blocks new Linux starts, project runs, repository opens and heavy Studio shortcuts. Interactive input remains available for saving or stopping work. The controller does not interpret arbitrary shell text. The separate offline Docker test container has a fixed 0.35 CPU limit. System daemons, boot and setup are outside the shell quota. Unregulated startup or project sessions stop at moderate. An unsupported or unacknowledged reduction triggers Stop, including on older guests.
3. Severe or 43 °C requests Stop, cancels retry and disarms unattended startup. Critical or 45 °C shortens the shutdown window from 20 seconds to 5 seconds. The existing watchdog checks every 5 seconds while the CPU runs. Forced exits can lose unsaved changes. These thresholds are application defaults, not universal battery safety limits.
4. After a heat stop, reopen the app when the device has cooled. Keep it visible for two minutes of normal readings (battery at most 37.5 °C when available). Missing triggering sensors, interrupted observation or new heat prevent early release. Restart manually. Commands are never replayed. The restriction and reduction tiers use shorter 60 and 30 second recovery intervals.
5. Power and battery applies the selected profile on next launch. Eco starts with one vCPU and up to 1 GiB. Balanced allows two vCPUs at 1 GiB. Performance uses the existing device ceiling of two vCPUs and up to 1.5 GiB. All profiles keep resource checks and thermal protection.
6. The connected Dashboard reports the latest protection state. It drops stale readings. A sudden disconnect can preempt the final warning. Android notifications depend on user permission.
7. The English and Georgian guide links to Android battery settings. Available charging options depend on the manufacturer.
8. A ready idle terminal releases the startup wake lock. Busy samples can renew a short lock. After a quiet minute, guest agent checks use the 20 second heartbeat instead of a separate five second poll.

## Local checks

Use the [checkout-local disposable AVD](beta5-local.md) only. Use a fresh app with the bundled debug guest, default Eco profile and synthetic project. Keep radios off. No signed feed, credentials or accounts are needed.

```sh
./gradlew --offline :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -I -B lab/test_verify.py -v
python3 -B -m unittest discover -s lab/linux
node --test tools/sealed/*.test.mjs app/src/test/js/terminal.test.js
./gradlew --offline -PisolatedChecks :app:assembleDebug :app:assembleDebugAndroidTest
export ANDROID_SERIAL=emulator-5582
export ANDROID_AVD_HOME="$PWD/build/beta3-qa/avd"
python3 -B -c "import sys; sys.path.insert(0,'tools/runtime'); import local_journey as l; l.guard(); l.install('debug',l.TEST)"
```

Run the standard isolated instrumentation suite with the display awake. Run the heat case separately. Only run after validating the checkout-local AVD with the guard above.

```sh
adb -s "$ANDROID_SERIAL" shell input keyevent KEYCODE_SLEEP
sleep 3
adb -s "$ANDROID_SERIAL" shell am instrument -w -e class dev.emocio.ThermalRuntimeAndroidTest -e thermalLab yes dev.emocio.uitest.test/androidx.test.runner.AndroidJUnitRunner
```

The test restores simulated battery and thermal inputs in finally. If interrupted, reset both with `cmd battery reset` and `cmd thermalservice reset` on the same guarded AVD. Verify the hold survives process loss, wait for cooldown in the foreground and confirm there is no automatic boot. Repeat the sleep case with `-e critical yes` to create a dedicated synthetic project, exercise its offline Docker check and verify critical stop. To check a simulated hot boot veto, use the isolated build with the additional local TLS lab flag `-PremoteLab` and add `-e checkAuto yes` to the instrumentation command. No reboot, pairing or hosted access is required. Before a release, pair the APK with a new validated runtime catalog containing the updated guest and ship the matching Dashboard.

## Physical validation still required

On supported, undamaged phones measure idle drain, sustained workload, sensor availability, actual CPU usage, charge behavior, thermal recovery and remote responsiveness. Compare equal tasks and screen states across profiles. Check normal operation under supervision first. Use simulation for extreme conditions. Never deliberately overheat a device.

## Local rehearsal results

- The standard debug build identified itself as 0.1.0-beta.6 (7). The unit suite passed 220 tests. Lint reported zero errors and three warnings (locale and storage). The normal debug APK excluded the lab certificates.
- Host suites passed 332 Python and 155 Node tests. Both ephemeral loopback TLS identities passed the browser check. Browser alerts used synthetic telemetry and a disposable browser.
- Isolated Android instrumentation reported 32 passes and five conditional skips. The sample passed all six host assertions. The sleeping tunnel, terminal recovery and thermal scenarios were separately enabled and passed. Hosted identity and device enrollment were outside this run.
- With the display off, the guest acknowledged unrestricted, 70% and 35% budgets. The test checked that the idle wake lock was released. A severe stop and a critical stop each unmounted the workspace. Both holds survived process restart, were still present at 75 seconds and cleared after the two-minute window without a new Linux start.
- The Docker test initially assumed an active starter project. The test now seeds a fresh synthetic project in the disposable workspace. The offline container and simulated hot-boot veto passed with the screen off. A separate nonthermal crash recovered in 7.843 seconds without appending the synchronized marker twice.
- The final test left the disposable app under its expected critical hold. Both system sensor overrides were reset and the test emulator was closed. Use a fresh isolated AVD for another rehearsal.
