# Emocio 0.1.0-beta.3 local checks

Version code 4. This branch adds managed access to the enrolled app. The published beta.2 and its signed feeds are independent. Nothing here authorizes a deployment.

## How it works

- Install or update Linux explicitly. Catalog 5 includes the guest CPU and agent-process monitor. Older working disks can boot without an update. Missing readings remain unavailable.
- Start the terminal and choose **Encrypted relay**. Pair by QR on a private browser. **Remember browser** covers the current session only. **Trust device** asks for separate Android approval. Open **Trusted devices**, compare all 12 characters, then approve. Keep the address without the QR fragment. Never save or share the fragment.
- A trusted profile can use **Reconnect** after a new relay session starts. End the manual connection before enabling **Always-on** on Android. After reboot and first unlock, a configured, registered phone with an installed terminal and trusted browser starts a new shell without launching the app. This does not restore running jobs. No commands or agent prompts are replayed.
- With Always-on active the open tab can retry for up to 15 minutes. Check any interrupted command before submitting it again. A lost network can leave the original job running. A VM failure can replace the shell.
- **Dashboard** shows the live Android report over the encrypted session. Uptime and CPU describe Linux. Available RAM, free space, battery and thermal state describe Android. Agent flags indicate observed processes, not account health. Samples expire after 90 seconds. The hosted dashboard has no automatic shell commands, project upload or live preview.
- **Stop remote access** leaves Linux running and ends automatic access when acknowledged. Verify Always-on is off in Android if disconnected during Stop. Revoke the matching code in Android to invalidate a browser even when it is offline. Forgetting the browser locally does not revoke it on Android.

## Local integration only

Use a fresh, isolated ARM64 API 36 Emocio AVD on port 5582 with its AVD home under `build/beta3-qa/avd`. The recovery check reboots this disposable instance twice, toggles its radios and removes its test approval. It refuses a primary AVD. Use an English UI, both radios enabled, no lock PIN, no unrelated apps, accounts or trusted profiles. Keep other emulators out of all commands. Use an existing Python environment with Playwright and installed Chrome. Do not enable tracing or browser recording.

1. Run `./gradlew --offline :app:packageRuntime` with the pinned offline inputs, then `java tools/runtime/Catalog.java build/one-tap/assets/runtime build/runtime-feed 5 --lab` into a new folder. Run `python3 -I -B tools/runtime/check_guest.py build/runtime-feed`. This lab key is temporary.
2. Build with `./gradlew --offline -PinstallerLabTests -PenrollmentLab :app:assembleInstallerLab :app:assembleInstallerLabAndroidTest :app:testInstallerLabUnitTest :app:lintInstallerLab`. Use only dev.emocio.enrollmentlab.
3. In separate local terminals run `node tools/sealed-lab.mjs ui` and `node tools/runtime/onboarding-avd.mjs --browser`. Keep the managed fixture alive for the entire check. It uses an isolated registry with a one-use invitation valid for 10 minutes. Run `tools/sealed-browser.command --check`. Only the two Android ports below are forwarded. The browser uses separate loopback TLS listeners.
4. On the verified disposable AVD, run the following from the repository root.

```sh
export ANDROID_SERIAL=emulator-5582
adb -s "$ANDROID_SERIAL" reverse --no-rebind tcp:19446 tcp:19446
adb -s "$ANDROID_SERIAL" reverse --no-rebind tcp:18791 tcp:18791
adb -s "$ANDROID_SERIAL" install --streaming app/build/outputs/apk/installerLab/app-installerLab.apk
adb -s "$ANDROID_SERIAL" install --streaming app/build/outputs/apk/androidTest/installerLab/app-installerLab-androidTest.apk
adb -s "$ANDROID_SERIAL" shell am instrument -w -e installCase resume -e class dev.emocio.InstallerBootTest dev.emocio.enrollmentlab.test/androidx.test.runner.AndroidJUnitRunner
python3 -B tools/runtime/check-managed-recovery.py --disposable-avd
```

5. Check the Android setup result and browser milestones. The Android test decodes the ephemeral QR in memory, matches the comparison code and uses Android approval controls. It shuts down Linux cleanly with the preference preserved before the first reboot. The browser uses a temporary profile, checks an unrelated profile is denied and verifies the same shell and exactly one marker after the outage. It checks browser Stop, then Android revocation and graceful Linux shutdown before the negative boot check.
6. Restore both radios in case of an interrupted test, stop both local processes, remove the two reverse mappings and shut down the disposable AVD. Do not reuse the test registry or a lab pin for distribution.

## Local verification results

- Built debug, enrollment lab and unsigned release APKs. The release configuration enables managed boot and excludes lab access. Each of the three unit test suites passed 188 tests. Lint reported zero errors and three existing warnings.
- Node passed 147 tests. Python passed 234 across five suites. The local Catalog 5 initrd contains the exact guest monitor from this checkout.
- On an isolated ARM64 API 36 emulator, 32 Android tests and six saved-file checks passed. The managed integration used a separate enrolled test package, a temporary signing key for the catalog, loopback services and a temporary Chrome profile.
- The integration paired by QR, checked explicit approval and closed Chrome. After a reboot and first unlock the trusted profile reconnected without a QR, the dashboard received current metrics and a new profile could not connect. With the screen asleep, the test disabled and restored Wi-Fi and cellular data. It verified the same Linux shell and one copy of the marker. Browser Stop disabled Always-on. Android revoked the browser and a second reboot did not start the service.
- One earlier run timed out waiting for a combined shell and count result after reconnect. The test now checks terminal focus, shell identity and marker contents separately. A passing run does not establish a long-term failure rate.
- No production key, deployment, account-backed agent task, physical device or 24-hour run was involved.

## Later deployment prerequisites

Review and sign catalog 5 independently. Keep feeds 1–4 and the existing registry. Update the managed relay and browser UI together before distributing the new APK. Preserve the device protocol, challenge and signature headers at the reverse proxy. Protocol v2 authenticates the operation and offer bytes. The older signed QR-only protocol remains supported. Never enable the unauthenticated lab listener, local trust anchor or emulator bridge on public services.
