# Emocio

A local Android prototype for checking a spare device and trying a small, repeatable code change. Switch between English and Georgian from the top bar. No account, network permission, remote service or API key is required.

## Run

Open this folder in Android Studio. Use JDK 17, Android SDK 36, Android SDK Build Tools 35.0.0 or the compatible SDK default, and a dedicated virtual device. The first build fetches the Gradle plugins and test packages.

```sh
./gradlew :app:assembleDebug
adb devices
adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 shell am start -n dev.emocio/.MainActivity
```

Replace `emulator-5580` with the serial of the intended emulator. Our test profile is `Emocio_API_36` with an Android 16 ARM64 system image, 4 cores, 4 GB RAM and an 8 GB data partition. On the development Mac the emulator can also be started from the SDK.

```sh
"$ANDROID_HOME/emulator/emulator" -avd Emocio_API_36 -gpu swiftshader_indirect -no-snapshot -port 5580
```

## Walkthrough

1. Tap **Check this device** to see Android version, ABI, total RAM and free app storage. Emulator detection uses Android build hints. It is best effort.
2. Tap **Review sample fix**. The APK copies the bundled `lab/checkout/shipping.py` to its private files. Free shipping should start at exactly 100 GEL, or 10,000 tetri.
3. Force-stop and reopen the app to check recovery. **Apply sample fix** changes `>` to `>=` in that copy. Reopening a finished exercise shows the saved result. The exercise has a single identity. The app refuses to replace an unrecognized file.
4. On the Mac, run `tools/check-sample.sh emulator-5580` to extract the debug app's private sample using ADB, verify all six cases, and display a one-line Git diff. This script accepts emulators only.

The initial resource check is local. The sample is a deterministic edit. Git, Docker, real AI agents, sleeping devices and remote jobs have not been validated on a physical phone. The 1 MiB free-space guard is just for this tiny exercise.

## Linux inside the emulator

Install the debug APK first. On macOS with the dedicated ARM64 AVD running, use the [offline lab](lab/linux/README.md) to boot Linux inside Android, make two Git commits, run the sample in Docker and check the local Codex protocol. The Mac prepares files and runs ADB. QEMU and the entire guest workload run on the emulator.

```sh
tools/linux-lab.sh emulator-5580
```

Reopen the app and check the device report. Scroll down to the ADB results. The APK only reads a local summary in debug mode on a detected emulator. It cannot yet provision or start the VM. The sample edit uses a fixed replacement. Model access and hardware compatibility remain untested.

## Verification

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -I -B lab/test_verify.py -v
python3 -B -m unittest discover -s lab/linux
```

Run the following on a dedicated emulator with no other Android target connected. Gradle can uninstall the test application and its data, so reinstall the APK for a manual demo afterward.

```sh
./gradlew :app:connectedDebugAndroidTest
```

The negative control `python3 -I -B lab/control/verify.py lab/checkout/shipping.py` must return exit 1 at 10000. A saved correction should produce `PASS 6`. The verifier rejects files outside the three exact exercise variants. Keep personal or generated code out of the exercise.
