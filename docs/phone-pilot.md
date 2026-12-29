# Emocio · First test on a physical phone

This local debug build is for diagnostics. Its application ID is `dev.emocio.phone`. It stores data separately from the standard app and the emulator tests. Use a trusted test device only. Developers with ADB access can read the debug app's data.

**Physical device compatibility is still unverified.** The APK check verifies packaging and ELF segment alignment. Test Linux startup, 16 KiB page support, power consumption and agent support separately. Keep emulator results out of phone reports.

## Prepare the APK on a Mac

Set up the [project tools and local cache](../README.md) first. Run the commands from the repository root. Build `-PphonePilot` separately, without relay or emulator test flags.

```sh
./gradlew --offline -PphonePilot :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -B -m unittest discover -s tools -p test_check_apk.py
mkdir -p build/phone-pilot
cp app/build/outputs/apk/debug/app-debug.apk build/phone-pilot/Emocio-phone.apk
python3 -B tools/check-apk.py --phone build/phone-pilot/Emocio-phone.apk
```

Keep the SHA-256 digest printed by the last command with this exact APK. Other debug builds overwrite the same Gradle output file. Verify the copy after transfer. If verification fails, do not install the APK.

## Requirements and limits

- **Android and CPU.** The APK requires API 26 or later. The Linux pilot runs only on physical devices with API 34–36, `arm64-v8a` as the primary ABI and a page size of 4 or 16 KiB. Diagnostics remain available wherever the APK installs. Emulator detection relies on Android properties and can misclassify devices.
- **Memory and cores.** Linux will not start if Android reports low memory or less than 1.5 GiB of available RAM. The guest gets 1024 MiB when available RAM is at least 1.5 GiB but below 2 GiB, and 1536 MiB from 2 GiB up. With fewer than three available CPU cores, the guest gets one virtual CPU. Otherwise it gets two. QEMU uses software emulation.
- **Storage.** After installing the APK, allow about 2.7 GiB of free space for the first terminal launch or 1.7 GiB for standalone Codex mode. The modes share system files and have separate workspace disks. The report estimates space for first install, the current launch and upgrades. Repairing damaged system files may require more space.
- **Network.** The phone build binds its browser server to loopback only. It disables AVD network addresses, the lab certificate, the hosted relay and automatic startup after reboot. This test requires no public service or account.

## First launch

Set `PHONE_SERIAL` to the ADB serial of the test phone the user selected and approved. Verify the model before installing. If an app with the same ID already exists, update it with `-r` and an APK signed with the same key. Stop if the signatures conflict. Uninstalling the app also deletes its workspace disks.

```sh
adb -s "${PHONE_SERIAL:?Select the approved phone}" shell getprop ro.product.model
adb -s "$PHONE_SERIAL" install -r build/phone-pilot/Emocio-phone.apk
adb -s "$PHONE_SERIAL" shell am start -n dev.emocio.phone/dev.emocio.MainActivity
```

1. Start with the device report. Record the Android version, ABI, page size, core count, available RAM and free storage. Note charging state, battery temperature and thermal status. Skip unavailable sensor readings.
2. If resources allow, tap **Start Linux terminal**. Grant notification permission to stop Linux from the notification, or use the in-app button if you decline. Refresh the report after startup. Record the timestamp, Linux memory and core count, and the timings for boot, PTY, Git and the sample calculation. This is a short test.
3. Open the terminal. At an empty shell prompt, use **Studio** to create a test project with a unique name. Review and approve each operation separately as you create the project, list projects and check the active project. Avoid personal code, account sign-ins and model tasks.
4. Run `date; sleep 15; date` in the terminal. Immediately go to the home screen and turn off the display for 30 seconds. When you return, compare the timestamps, verify that the same session is active and check the battery readings again.
5. Stop Linux from the notification or the app. Wait for confirmation, restart the terminal and check the active project. Stop Linux again.

Report the device model, APK hash, measurement time and outcome of each step. Include any steps you skipped. A successful short run leaves long-term stability and provider connectivity unverified.
