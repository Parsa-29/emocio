<p align="center">
  <a href="https://emocio.dev/"><img src="docs/images/emocio.png" width="100%" alt="Emocio — Turn your spare Android into an agent server for Claude Code and Codex"></a>
</p>

<p align="center">
  <a href="#get-started"><b>Get started</b></a> &nbsp;·&nbsp;
  <a href="https://emocio.dev/">Website</a> &nbsp;·&nbsp;
  <a href="https://emocio.dev/docs">Docs</a> &nbsp;·&nbsp;
  <a href="https://emocio.dev/docs/api">API</a> &nbsp;·&nbsp;
  <a href="docs/guides/index.md">Markdown guides</a> &nbsp;·&nbsp;
  <a href="skills/emocio/SKILL.md">Agent skill</a>
</p>

**Emocio runs a Linux workspace on Android.** Ask Claude Code or Codex to fix a bug, run the tests, then review the changes from a paired browser. The shell, Git repository and development tools run on the Android device. Your AI provider runs the model and receives the context you send.

## Inside the app

<p align="center">
  <a href="docs/images/home.png"><img src="docs/images/home.png" width="30%" alt="Agent server home with free storage, available RAM and agent sign-in settings"></a>&nbsp;
  <a href="docs/images/report.png"><img src="docs/images/report.png" width="30%" alt="Device report showing Android version, ARM64 architecture, Linux readiness and storage requirements"></a>&nbsp;
  <a href="docs/images/controls.png"><img src="docs/images/controls.png" width="30%" alt="Server controls for a running terminal with browser, relay and Stop actions"></a>
</p>
<p align="center"><sub>Android emulator · Tap any screenshot to enlarge it</sub></p>

## Get started

[Download the Android beta and checksum](https://github.com/Parsa-29/emocio/releases/tag/v0.1.0-beta.5) · **Invitation required** · ARM64 · Android 14–16

Enter your invitation and select **Install Emocio** to set up Linux, Codex and Claude Code. Keep the device online during installation. Sign in to each provider separately when you are ready. This beta has been tested on an Android 16 emulator. Physical device compatibility is still unverified.

**Upgrading from beta.4?** Save your work and stop Linux. Install the new APK over the existing app and keep its data. If Update center shows Catalog 6, start Linux with your existing disk.

**Moving a project from your Mac?** Follow the [workspace transfer guide](tools/migration/README.md) to review the files and create a local export. Pair with the [Dashboard](https://app.emocio.dev/), choose **Move from Mac** and import the project before approving optional skills.

### Local developer setup

Follow the [build steps](#developer-setup) to install the bundled debug APK on a dedicated ARM64 emulator. For the smaller installer, see [one-tap Linux setup](docs/runtime-installer.md). It downloads the guest on first use and can resume an interrupted transfer.

Switch between English and Georgian in **Settings**.

1. **Check the device.** Tap the Linux status card to see available RAM, free storage and the space needed for this installation.
2. **Start Linux.** Tap **Start Linux terminal**. The terminal opens when Alpine is ready. On a fresh disk, Emocio creates a local Git project called `starter`.
3. **Try it offline.** Run these commands in the Android terminal to check the shell and selected project.

   ```sh
   tty
   git --version
   emocio where
   ```

4. **Choose an agent.** Open **Studio** and select **Claude Code** or **Codex**. Codex is bundled. For Claude, choose **Install Claude Code** first. Select **Sign in**, then **Start in the active project**. Review each command before sending it. Online tasks use your account allowance.
5. **Leave the terminal running.** Tap **Back** to return to **Server controls**. Reopen the terminal to continue the same session, or tap **Stop** to close Linux and unmount the disk.

## Agent Studio

Use [Studio](docs/studio.md) to choose a project and agent. To inspect local edits, open **Git and files** and choose **Show Git changes**.

| Goal | How to do it |
| --- | --- |
| Work from a browser | Choose **Enable Web Terminal** in [Server controls](docs/web-terminal.md) and enter the single-use code in the browser on the same Android device. |
| Use an agent's own client | Follow the [Claude Code and Codex pairing guide](docs/remote-workflows.md) to start a Remote Control session. |
| Bring a project from your Mac | [Stage a copy](tools/migration/README.md), review the files and send them through a paired browser. Use the [transfer guide](docs/portable.md) for backups, sync and skills. |
| Bring your coding preferences | Preview [skills and instructions](tools/harness/README.md) before applying them. Imported MCP configurations start disabled. |
| Review a GitHub change | Open the [GitHub workspace](#run-from-the-app), run a Codex task and inspect its proposed diff before saving a local commit. |
| Check the result | Use [development tools](docs/devtools.md) or open a [static HTML preview](docs/guest-dashboard.md) in the local browser lab. |

## What stays on the device

- **Files and packages** persist on the Linux disk across clean restarts. The terminal and the GitHub workspace use separate disks. Clearing app data or uninstalling Emocio removes both.
- **Agent sign-ins** are temporary by default. [Studio](docs/studio.md) offers per-profile login storage protected by Android Keystore. An interrupted shutdown can require a fresh sign-in.
- **Remote access** requires pairing. A connected client can run commands and read files. Keep pairing codes private, start with a test project and review changes before applying them.

## Linux terminal

<details>
<summary><b>Terminal packages, browser connections and automatic startup</b></summary>

The terminal runs an ARM64 Alpine guest with an interactive PTY. Try `apk add --no-cache jq` or `setup-claude`. See the [terminal guide](docs/linux-terminal.md) for network destinations and storage limits. Stop the terminal before switching to the GitHub workspace.

- **Web Terminal** serves the browser client on Android at `http://127.0.0.1:18787/`. Use the [connection and revocation guide](docs/web-terminal.md). The separate **Connect Mac via ADB** option uses the [Mac launcher](tools/web-terminal.command).
- **Encrypted relay** uses a one-time QR code. On a registered device, pair with the [web terminal](https://app.emocio.dev/) and open Dashboard to view server metrics. Developers can use the [local lab](docs/sealed-relay.md) with `-PremoteLab`.
- **Remote HTTPS** connects to a [gateway you operate](docs/remote-https.md). Its operator has full access to the Linux terminal.
- **[Trusted devices](docs/guides/remote/relay.md)** lets you approve a browser on Android for future sessions. **Remember browser** covers up to 15 minutes in the current session. With **[Always-on](docs/guides/remote/background.md)**, Emocio starts a new shell after a reboot and the first unlock. **Stop remote access** turns off automatic reconnection.

</details>

## Run from the app

<details>
<summary><b>GitHub repositories, Docker checks and Codex tasks</b></summary>

1. Stop the terminal. Under **Tools**, select **Install GitHub workspace** or **Start GitHub workspace**. In the installer build, choose **GitHub workspace · Docker &amp; Codex**. Allow 1.7 GiB of free storage after installation for this mode. Updates may require more space.
2. The app checks Linux, Git, Docker, Codex and TLS connectivity to OpenAI. Git and the sample container can work offline. A separate 128 MiB disk holds the shipping exercise and its commits.
3. For the online exercise, tap **Sign in with ChatGPT**. Use the code only at [OpenAI device login](https://auth.openai.com/codex/device) in a trusted browser. Never send it to another person. See the [Codex sign-in guide](https://developers.openai.com/codex/auth/) if device login is disabled. This debug build keeps credentials for the running session only.
4. Tap **Run sample with Codex** to send the bundled shipping function and one instruction to Codex using your ChatGPT allowance. This button never submits automatically. The model provides the proposed code, the guest checks its exact contents and runs two boundary checks in an isolated Docker container, then saves and commits it. A solved workspace shows the stored correction and prevents a duplicate submission.
5. For your own task, open **GitHub repositories**. Try **octocat/Hello-World**, enter an exact owner/repo, search by keyword or use @owner. For private repositories, choose **Connect GitHub** and supply a fine-grained, selected-repository token with Contents read-only. An empty search then lists accessible repositories. Use only projects you are allowed to share with OpenAI.
6. Select a repository to fetch its default branch or reopen the local copy. Sign in to ChatGPT, return to the repository, enter a task, and tap **Run with Codex**. This sends the prompt and requested repository context to OpenAI. Each run uses your account allowance. Follow tool activity and streamed responses or tap **Cancel task**. Review the full proposed diff and choose **Save local commit** or **Discard proposal**. There is no automatic synchronization or push.
7. **Sign out of ChatGPT** ends the Codex login. For GitHub use **Switch repository** then **Forget GitHub token**. Stopping Linux clears both credentials and any pending proposal, keeping local copies. A Linux restart also needs a new login. No Android root, external daemon, ADB provisioning, API key, or host project is needed.

See [runtime limits and verification](lab/linux/APP.md) for details about persistence and local checks.

</details>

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

<details>
<summary><b>Check a sample code change offline without a provider account</b></summary>

1. Tap **Check this device** to see Android version, ABI, total RAM and free app storage. Emulator detection uses Android build hints. It is best effort.
2. Tap **Review sample fix**. The APK copies the bundled `lab/checkout/shipping.py` to its private files. Free shipping should start at exactly 100 GEL, or 10,000 tetri.
3. Force-stop and reopen the app to check recovery. **Apply sample fix** changes `>` to `>=` in that copy. Reopening a finished exercise shows the saved result. The exercise has a single identity. The app refuses to replace an unrecognized file.
4. On the Mac, run `tools/check-sample.sh emulator-5580` to extract the debug app's private sample using ADB, verify all six cases, and display a one-line Git diff. This script accepts emulators only.

</details>

## Separate developer lab

<details>
<summary><b>Boot the guest and run Git and Docker checks from a Mac</b></summary>

Install the debug APK first. On macOS with the dedicated ARM64 AVD running, use the [offline lab](lab/linux/README.md) to boot Linux inside Android, make two Git commits, run the sample in Docker and check the local Codex protocol. The Mac prepares files and runs ADB. QEMU and the entire guest workload run on the emulator.

```sh
tools/linux-lab.sh emulator-5580
```

The older lab stores a transcript in `build/linux/vm.log`. On supported emulators the live in-app card supersedes imported lab summaries. The APK never starts this developer script. The developer lab never requests a model turn. Physical phone compatibility is untested.

</details>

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

<details>
<summary><b>Additional checks for the installer and terminal</b></summary>

```sh
python3 -B -m unittest discover -s tools/runtime
node --test app/src/test/js/terminal.test.js
```

For local Catalog 6 development, see the [beta.5 checks](docs/beta5-local.md), [beta.4 workspace checks](docs/beta4-local.md), [project transfers](docs/portable.md) and [browser controls](docs/desk.md).

See [the installer lab](tools/runtime/README.md) for the local catalog and download server, and [the project checks](AGENTS.md) for the browser and remote access suites.

</details>

---

[Emocio](https://emocio.dev/) · [Agent Studio](docs/studio.md) · [Local MCP server](tools/emocio-mcp/README.md) · [Report an issue](https://github.com/Parsa-29/emocio/issues)
