# In-app Linux with an optional Codex task

This page describes the Codex mode. [Terminal mode](../../docs/linux-terminal.md) uses a separate disk and HTTPS policy.

## Local boundary

This is a debug prototype for the dedicated 4 KiB page ARM64 Android 16 emulator. The Mac builds and installs the application. The app starts Linux as its own Android UID. There is no computer-side Linux VM, shell-provisioned image, root access or inbound TCP port. The older ADB developer lab remains offline.

The system image is a QEMU snapshot. A second, 128 MiB ext4 volume in private no-backup storage contains the guest Git repository. The app verifies the bundled seed on first creation only. A different size or a mount failure stops the session and preserves the existing disk. Guest boot distinguishes both drives by serial. Docker state, tool caches and login credentials do not share the project volume. A synchronous mount and an atomic file replacement protect the sample. On boot the sole writer can recover a verified change interrupted between file replacement and commit. Shutdown syncs and unmounts the volume. Clearing app data, test-runner uninstall and device reset remove it. This is local persistence without a backup or disk encryption supplied by Emocio.

## Running in the background

A visible Start action launches one unexported debug foreground service of type specialUse. The persistent notification exposes generic state and a Stop action. Allow notifications to see it. Closing an activity leaves the running session alone. Tap the notification to return. The service is non-sticky. Process death and reboot require a fresh manual start and login. They never retry an account task.

During startup, login, operations and shutdown, a partial CPU wake lock is bounded to 17 minutes. An idle guest releases that lock and waits on serial input or the next 20-second health check. A sleeping device, low memory, battery restrictions or lost connectivity can still interrupt service. This emulator test does not establish 24-hour uptime. Physical devices and Play distribution remain untested.

When stopping during installation the app can cancel a copy before a VM exists. Once launched it waits for the guest’s serial protocol to become ready, requests shutdown once and requires the unmount acknowledgement. A hung guest can still exceed a deadline and fail. The snapshot OS is replaceable. The user volume is retained.

## Network and identity

QEMU keeps `-nic none`. A guest-only loopback CONNECT proxy transports opaque TLS streams through virtio serial to an Android client of an app-private Unix socket. The debug manifest adds INTERNET. Both ends allow only auth.openai.com, auth0.openai.com, chatgpt.com, api.openai.com, api.github.com and github.com on 443. The relay uses Android DNS, checks the resolved public IPv4 address and connects directly to that address. No LAN, IPv6, cleartext web browsing or container network is provided. A validated TLS handshake with auth.openai.com is the startup connectivity probe. It says nothing about account privileges, credits or future availability.

The app checks Codex CLI 0.180.0 under an unprivileged guest UID. It uses the [official app-server protocol](https://learn.chatgpt.com/docs/app-server) with [ChatGPT device login](https://developers.openai.com/codex/auth/). The OpenAI page is fixed, the code appears in a secure window, and raw guest replies are excluded from Android logs. The user enters the code directly on the official page. The session uses ephemeral credentials and a tmpfs home. The UI confirms the login ID and account type before enabling a task. Use a trusted test AVD. A debug build is inspectable by a developer with ADB access.

## GitHub workspace

The debug app sends framed requests to the Linux session over the private serial channel. The guest uses GitHub API GETs for discovery and HTTPS Git fetch for the default branch. GitHub sign-in is independent of ChatGPT. Use a fine-grained token restricted to selected repositories with Contents read-only. The app checks token syntax only and cannot verify every scope. The guest holds the token in memory and passes it to Git through the process environment for private fetches and access checks. Never supply a token in a query, task, chat or command line. Forget it in the picker or stop Linux.

Projects live under /workspace/projects by GitHub repository ID and visibility. The first fetch stores one shallow bare Git copy without a remote. Reopen validates access and uses the saved local head without pulling. Forgetting credentials and signing out do not erase local data. Bare Git objects include the original files, even those screened from the tools. The emulator and its backups or snapshots must be trusted. No GitHub push, arbitrary shell, dependency installation or code execution is available for repository tasks.

A user action grants one ephemeral isolated thread access to list, read and propose tools. The caller sends file names and text to OpenAI on demand. Filtering of common secret formats, dotfiles, symlinks and binary files is best-effort. Only use repositories approved for model access. Initial limits are 16 MiB reported repository size, 2,000 tree entries, 8 MiB of candidate files, 64 KiB per text file and 256 KiB cumulative tool context. A task allows 6,000 UTF-8 bytes. A proposal covers up to eight changed or new files, 96 KiB total and a full diff of up to 32 KiB. Oversized proposals fail without a partial commit.

Live activity reports tool calls and agent-visible text. Cancellation discards unfinished work. Saving a reviewed proposal atomically advances a single local Git reference using its previous head. The next checkout reclaims interrupted staging directories. A saved change survives Stop. A pending review lives in memory until saved, discarded or stopped. The Docker verifier below applies only to the shipping exercise.

## What a successful shipping run means

A startup check creates a temporary Git commit. Separately the workspace displays its own persistent commit. A local Docker image runs Python without networking, writable root, capabilities or root credentials. The guest first checks that the original shipping fixture still fails at the threshold. A user action starts one ephemeral read-only Codex thread with a fixed question and the original exercise. Model requests use account allowance. There is no free-form terminal or arbitrary project access.

Only the final answer of the matching completed turn is eligible. The code must match the known correction byte for byte after Markdown and newline normalization. The guest checks both 9999 and 10000 tetri inside the container before saving the actual candidate and committing it. Unexpected answers cannot replace the file. A restored correction is shown as saved, without claiming that a new model turn ran.

## Reproduce on Emocio_API_36

Run the verification commands in the root README before login. For an existing workspace install the update with `adb install -r`. Use a clean test target only for first-install tests. Record the short workspace hash and compare it after Stop and restart, then after an Android force-stop and cold launch. Check the QEMU process belongs to the app UID. Never record a sign-in code or export account data. The app mirrors only the validated shipping fixture for the independent host verifier. Check the current guest state first and confirm the export matches it.

```sh
test "$(adb -s emulator-5580 emu avd name | head -1 | tr -d '\r')" = Emocio_API_36 || exit 1
mkdir -p build/proof
adb -s emulator-5580 exec-out run-as dev.emocio cat no_backup/trial-proof/shipping.py > build/proof/shipping.py
python3 -I -B lab/control/verify.py build/proof/shipping.py
```

The original fails at 10000. Expect PASS 6 only for the model correction. The old manual exercise checked by `tools/check-sample.sh` is unrelated. Real phone performance, unattended operation and long-term retention have not been evaluated.

## Local emulator evidence

On Emocio_API_36, the debug APK cold install reached READY in 21.2 seconds and established TLS after another 1.1 seconds. QEMU and the Android process shared UID 10224. The initial guest repository at `c74e92865f` and the original file bytes survived an orderly restart and an Android force-stop followed by a cold launch. The two runs took 19.7 and 23.9 seconds to reach READY. The account flow returned a real device code. A separate test of cancellation returned to the signed-out UI. The checks before authorization covered 38 JVM tests, four Android tests, 55 lab tests and six host verifier tests. Lint reported no issues. The separate manual sample passed six host cases. These observations do not establish authenticated model execution or predict timing on a physical device.
