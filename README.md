# Emocio

Turn a spare Android device into a personal Linux workspace for coding agents.

Emocio runs an ARM64 Alpine guest inside an Android debug app. Your files and installed packages live on the device. Claude Code and Codex use their own online accounts for inference. The app includes a terminal, a local Git workspace and an optional encrypted browser client.

**Experimental pilot.** Tested on an ARM64 emulator. Physical performance, battery use and continuous availability still need validation. Use synthetic projects on a trusted test device. The hosted relay addresses in this source are examples. There is no public relay included in this build.

## One-tap Linux installer

See [the installer guide](docs/runtime-installer.md) for the separate ARM64
emulator package, resumable signed downloads, offline restarts and release
configuration. The default debug build keeps its bundled images.

## Agent Studio

Open **Start Linux terminal → Open terminal → Studio** to select a project, inspect tools, or launch Codex and Claude Code. Check each command before sending it to an empty prompt. Studio logins are temporary by default. Each has a separate opt-in Keystore record, independent of the original shell. A fresh terminal initializes the synthetic starter project. See [remote pairing, project sync, MCP and Docker](docs/remote-workflows.md). The guest can now use the bundled Git and Python without installing packages.

[Studio walkthrough and verification status](docs/studio.md) · [Project transfer](tools/migration/README.md) · [Skills and instructions](tools/harness/README.md) · [Physical pilot checklist](docs/phone-pilot.md)

### Try a project

1. Start the Linux terminal. Use the starter project or [stage a reviewed copy](tools/migration/README.md) with `tools/migration/emocio migrate`. The Mac CLI only prepares a local folder. Upload the reviewed folder from a paired [local browser](docs/sealed-relay.md).
2. Check the selected project with [development tools](docs/devtools.md). The [browser dashboard](docs/guest-dashboard.md) can display a reviewed static HTML preview.
3. Sign in with `emocio login claude` or `emocio login codex`. Run `emocio supervise claude` or `emocio supervise codex` for a foreground Remote Control session. Stop it with Ctrl+C. Confirm connectivity in the provider's client before sending any task.


## Linux terminal

[Always-on](docs/sealed-relay.md#always-on) is opt-in on Emocio_API_36 with `-PremoteLab`. Approve a trusted browser, turn off Web Terminal, then select **Always-on · Off** and confirm. After Android restarts and the user first unlocks it, the foreground service starts a new Linux terminal and waits for an approved browser. Stop disables future automatic starts.

The following settings are also off by default. In the local relay lab, [Trusted devices](docs/sealed-relay.md#trusted-devices) lets you approve a private browser across Linux restarts and revoke it from Android. [Remember Claude login](docs/linux-terminal.md#remember-claude-login) restores a login across clean Linux stops. [Remember browser](docs/sealed-relay.md#return-after-quitting-chrome) lets a trusted Chrome profile reconnect to a running session without another QR. This browser change is local until the trusted web UI is explicitly deployed.

Use **Start Linux terminal** on the debug emulator to boot a separate persistent Alpine shell with an interactive PTY. Open the terminal and run `apk add --no-cache jq` or `setup-claude`. Run `claude` to begin interactive setup. Stop the current VM before switching to the Codex workflow. See [terminal setup, supported network destinations and shutdown](docs/linux-terminal.md).

For the Android-hosted server tap **Enable Web Terminal**, open `http://127.0.0.1:18787/` in the Android browser and enter the one-time code. A separate Mac-only option **Connect Mac via ADB** supports the old [launcher](tools/web-terminal.command). See the [connection, screen-off and revocation guide](docs/web-terminal.md).

On the enrolled emulator, use **Encrypted relay** to pair with the [hosted browser terminal](docs/hosted-relay.md) using a one-time QR. The `-PhostedRelay` build uses public HTTPS and a device key. The [local relay lab](docs/sealed-relay.md) uses `-PremoteLab` instead. Both modes require explicit initial pairing. Cross-restart browser trust is available only in the local lab.

For a browser on another network, **Remote HTTPS** connects outbound to a [trusted gateway you operate](docs/remote-https.md). This mode gives the gateway operator full access to the Linux terminal. It is off by default.

## Run from the app

1. Allow 1.7 GiB of free storage after installation. Open Emocio, tap **Install and start** or **დააყენე და გაუშვი**, and allow notifications to see the running session and its Stop action. Once started you can use Home or turn the screen off. Updating an older test APK can temporarily need extra space while replacing the OS image.
2. The app checks Linux, Git, Docker, Codex and TLS to OpenAI. Git and Docker work offline. The separate 128 MiB workspace keeps the shipping exercise and its commits. **Stop** syncs and unmounts the volume. **Start Linux** opens it again. Uninstalling or clearing app data removes it.
3. For the online exercise, tap **Sign in with ChatGPT**. Use the code only at [OpenAI device login](https://auth.openai.com/codex/device) in a trusted browser. Never send it to another person. See the [Codex sign-in guide](https://developers.openai.com/codex/auth/) if device login is disabled. This debug build keeps credentials for the running session only.
4. Tap **Run sample with Codex** to send the bundled shipping function and one instruction to Codex using your ChatGPT allowance. This button never submits automatically. The model provides the proposed code, the guest checks its exact contents and runs two boundary checks in an isolated Docker container, then saves and commits it. A solved workspace shows the stored correction and prevents a duplicate submission.
5. For your own task, open **GitHub repositories**. Try **octocat/Hello-World**, enter an exact owner/repo, search by keyword or use @owner. For private repositories, choose **Connect GitHub** and supply a fine-grained, selected-repository token with Contents read-only. An empty search then lists accessible repositories. Use only projects you are allowed to share with OpenAI.
6. Select a repository to fetch its default branch or reopen the local copy. Sign in to ChatGPT, return to the repository, enter a task, and tap **Run with Codex**. This sends the prompt and requested repository context to OpenAI. Each run uses your account allowance. Follow tool activity and streamed responses or tap **Cancel task**. Review the full proposed diff and choose **Save local commit** or **Discard proposal**. There is no automatic synchronization or push.
7. **Sign out of ChatGPT** ends the Codex login. For GitHub use **Switch repository** then **Forget GitHub token**. Stopping Linux clears both credentials and any pending proposal, keeping local copies. A Linux restart also needs a new login. No Android root, external daemon, ADB provisioning, API key, or host project is needed.

See [runtime and verification](lab/linux/APP.md) for limits, persistence, and host verification. The older offline sample below remains independent of the Codex exercise.

## Developer setup

Open this folder in Android Studio. Use JDK 17, Android SDK 36, Android SDK Build Tools 35.0.0 or the compatible SDK default, and a dedicated virtual device. Use the macOS SDK with NDK 27.1.12297006, Python 3, BSD tar, cpio, mke2fs and curl on PATH. Set ANDROID_HOME to the SDK directory. A first build needs the Gradle plugins, test libraries and the pinned Alpine and Codex archives. Once cached in build/linux and Gradle, use --offline. The Android target for the VM is the 4 KiB page ARM64 debug emulator below.

```sh
./gradlew :app:assembleDebug
adb devices
adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 shell am start -n dev.emocio/.MainActivity
```

Replace `emulator-5580` with the serial of the intended emulator. Our test profile is `Emocio_API_36` with an Android 16 ARM64 system image, 4 cores, 4 GB RAM and an 8 GB data partition. On the development Mac the emulator can also be started from the SDK.

```sh
"$ANDROID_HOME/emulator/emulator" -avd Emocio_API_36 -gpu host -no-snapshot -port 5580
```

Use host graphics on the tested Apple Silicon Mac. If the host renderer is unavailable, try the emulator’s auto mode. To sample rendering, open the report and run `sh tools/measure-runtime.sh emulator-5580` once with Linux stopped and again after it is ready. The script resets only the app frame counters and scrolls the 1080 × 2340 report. Compare repeated runs under similar host load. See the [performance results and background checks](docs/runtime-performance.md).

## Optional sample walkthrough

1. Tap **Check this device** to see Android version, ABI, total RAM and free app storage. Emulator detection uses Android build hints. It is best effort.
2. Tap **Review sample fix**. The APK copies the bundled `lab/checkout/shipping.py` to its private files. Free shipping should start at exactly 100 GEL, or 10,000 tetri.
3. Force-stop and reopen the app to check recovery. **Apply sample fix** changes `>` to `>=` in that copy. Reopening a finished exercise shows the saved result. The exercise has a single identity. The app refuses to replace an unrecognized file.
4. On the Mac, run `tools/check-sample.sh emulator-5580` to extract the debug app's private sample using ADB, verify all six cases, and display a one-line Git diff. This script accepts emulators only.

The initial resource check is local. The sample is a deterministic edit. Git, Docker, real AI agents, sleeping devices and remote jobs have not been validated on a physical phone. The 1 MiB free-space guard is just for this tiny exercise.

## Separate developer lab

Install the debug APK first. On macOS with the dedicated ARM64 AVD running, use the [offline lab](lab/linux/README.md) to boot Linux inside Android, make two Git commits, run the sample in Docker and check the local Codex protocol. The Mac prepares files and runs ADB. QEMU and the entire guest workload run on the emulator.

```sh
tools/linux-lab.sh emulator-5580
```

The older lab stores a transcript in `build/linux/vm.log`. On supported emulators the live in-app card supersedes imported lab summaries. The APK never starts this developer script. The developer lab never requests a model turn. Physical phone compatibility is untested.

## Verification

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
python3 -I -B lab/test_verify.py -v
python3 -B -m unittest discover -s lab/linux
```

Run the following on a dedicated emulator with no other Android target connected. Use the isolated test application ID to keep the primary workspace intact. Rebuild the normal debug APK before installing it for a manual demo.

```sh
./gradlew -PisolatedChecks :app:connectedDebugAndroidTest
```

The negative control `python3 -I -B lab/control/verify.py lab/checkout/shipping.py` must return exit 1 at 10000. A saved correction should produce `PASS 6`. The verifier rejects files outside the three exact exercise variants. Keep personal or generated code out of the exercise.
