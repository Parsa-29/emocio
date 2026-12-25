# The in-app Linux session

## Boundary

The host builds a debug APK and installs it on Emocio_API_36. The UI runs on Android under dev.emocio. Starting, stopping and restarting a session do not use an ADB shell, a computer-side VM, a cloud account or Android root. The guest has no NIC, host mount, forwarding rule or shared Docker socket. This experiment targets a 4 KiB page ARM64 Android 16 emulator. Other devices and unattended background operation are untested.

## Build and boot

- Gradle calls `package_runtime.py` for debug builds. It reuses the Alpine and Codex archives in `build/linux` after SHA-256 verification. The Android guest is built from a fresh tree and excludes the developer lab's sample verifier. The Android NDK provides the host-side launcher compiler and ELF inspection tool.
- Android installs the launcher, musl loader, QEMU and its dependency closure in the APK's [native library directory](https://developer.android.com/ndk/guides/abis). The launcher ties QEMU's lifetime to the app using a parent death signal. The Android host library advertises that io_uring is unavailable, so QEMU uses its fallback backend. Android protection settings stay unchanged.
- `RuntimeFiles.kt` streams compressed resources to the app's private no-backup directory, verifies lengths and hashes and replaces each file atomically. It checks existing files on each start. Stop leaves installed base images on disk. The next start recovers incomplete files. An app uninstall removes these local data.
- `LocalRuntime.kt` starts QEMU directly using two software-emulated vCPUs and 1536 MiB of guest RAM. Only links to packaged libraries are created in writable storage. Changes to the guest disk live in a temporary snapshot. Stop terminates the VM and discards the active session.

## Reading the card

`GuestEvents.kt` accepts a strict order of events from the current process. The guest performs a local Git commit on a disposable text file. Docker uses the local image, a non-root container, a read-only filesystem, no capabilities and no network. It verifies that Python sums the integers from 1 to 100 to get 5050. The signed-out Codex service runs under an unprivileged guest UID. A monitor checks the Docker Unix socket and Codex account state every 20 seconds. A failed check, lost heartbeat or process exit invalidates readiness.

There is no external control API, interactive terminal or AI request in this test. The six Python sample tests described in the developer lab are independent. Do not combine the two results into a phone compatibility score.

## Verification on Emocio_API_36

Android 16, ARM64, 4 KiB pages, 4 virtual cores and 4 GB configured memory. ADB installed the debug APK, simulated UI taps and observed the app and its logs. No guest image, launch command or success report was supplied over ADB.

| UI action | Linux | Git | Docker container | Codex CLI | Both services ready |
| --- | ---: | ---: | ---: | ---: | ---: |
| Install and start | 15.6 s | 16.2 s | 32.0 s | 34.9 s | 39.5 s |
| Start Linux after Stop | 18.8 s | 19.4 s | 45.2 s | 55.3 s | 70.9 s |

Times are from the app's start event and exclude Android's APK installation. These two observations show variability in software emulation and do not predict phone performance. Three subsequent live checks passed on the initial session. Stop removed the child process. The second start had a new child PID and commit hash, with identical base disk inode, timestamp and size. The release build, physical devices, an authenticated agent and sustained service in the background remain untested.
