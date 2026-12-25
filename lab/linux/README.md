# ARM64 emulator lab

This development experiment runs inside the dedicated Android emulator under the ADB shell UID. Android stays unrooted. A disposable Linux guest has its own kernel and root user. The APK has no privileged runtime or networking code. Its debug device report shows the last locally imported test, which is a convenience for developers and can be edited by anyone with debug access.

## Reproduce

Use the APK and AVD from the [project setup](../../README.md). The tested Mac has Python 3, BSD tar, cpio, curl, mke2fs and adb on PATH. Allow several GiB on the Mac and at least 2 GiB free on the emulator. Set ANDROID_HOME to the SDK directory. Run one lab at a time.

```sh
python3 -B -m unittest discover -s lab/linux
adb -s emulator-5580 install --no-streaming -r app/build/outputs/apk/debug/app-debug.apk
tools/linux-lab.sh emulator-5580
adb -s emulator-5580 shell am start -S -W -n dev.emocio/.MainActivity
```

The first run needs HTTPS access on the Mac for missing archives. After provisioning, `tools/linux-lab.sh emulator-5580 --reuse` refreshes the initramfs and probes using the cached local guest files and installed disk. Run without that flag after changing packages, the sample, verifier or disk builder, or after an AVD reset. Reinstall the debug app after connected Android tests.

## What runs where

1. On the Mac, `prepare.py` verifies every cached or downloaded archive against `packages.lock` before extraction. The lock uses SHA-256 and preserves Alpine 3.22 aarch64 extraction order. Groups q, g and qg mean QEMU, guest and both. The CLI archive comes from the official @openai/codex npm package. Treat missing versions or hash mismatches as a failed setup. Do not silently substitute packages.
2. `image.py` builds an ARM64 kernel image, an initramfs, a 1280 MiB ext4 disk and a small Python filesystem for Docker. The host inputs are the pinned packages and the two lab files. Do not copy credentials or a personal repository into the guest.
3. ADB starts `boot.sh` in `/data/local/tmp/emocio-lab-v1`. QEMU uses two software-emulated cores and 1536 MiB of RAM. There is no KVM dependency, NIC, port forwarding, host volume or host Docker socket. Disk writes are discarded at shutdown.
4. The guest runs `probe.sh`. Git records the baseline and a scripted correction in /work. Docker uses a guest-only socket, cgroup v2, VFS and a local image import. The two containers use a read-only filesystem, no network and only read-only input files. The baseline must exit 1 at 10,000 tetri. The committed fix must pass all six cases.
5. Codex runs as an unprivileged guest user in an empty home. The CLI must report its version and accept `exec --help`. The [app-server protocol](https://developers.openai.com/codex/app-server/) check initializes over stdio and reads account state with token refresh off. It expects a signed-out response. It sends no prompt and starts no model turn.
6. `report.py` validates the ordered console markers. ADB copies only the five-line summary to the debug app. The script exits nonzero for a timeout, malformed report, missing check, failed probe or failed import. See `build/linux/vm.log` for the serial output and `build/linux/linux-lab.txt` for the summary after a completed run.

## Observed on Emocio_API_36

Two complete runs, one after disk provisioning and one with `--reuse`, returned the same results. The VM phases took 129 and 98 seconds respectively, excluding downloads and file transfer. These are individual emulator observations with other development tasks running.

| Probe | Observed result |
| --- | --- |
| Linux | aarch64 6.12.123-0-virt under QEMU 10.0.0 |
| Git 2.49.1 | Two local commits, a one-line diff and a clean tracked tree |
| Docker Engine 28.3.3 | Original returned `FAIL 10000 expected=0 got=500`, corrected copy returned `PASS 6` |
| Codex CLI 0.180.0 | Version, exec help, app-server initialization and signed-out account read |

Codex logged that a system bubblewrap executable was missing and it would use its bundled copy. No sandboxed Codex command or authenticated model turn was tested. Container isolation was exercised separately by Docker. The guest starts containerd first because starting it under dockerd timed out in an earlier software-emulated run.

## Limitations

The emulator lab checks developer-mode feasibility. It does not measure phone battery use, sustained background execution or performance on real devices. The next product milestone is to launch a packaged runtime under the app's own UID on the emulator, without an ADB shell. Keep phone compatibility ratings separate.
