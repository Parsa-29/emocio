# Emocio beta.4 local workspace checks

Version 0.1.0-beta.4 (Android version code 5) uses a Catalog 6 guest. This branch targets a local Android 16 ARM64 emulator, a synthetic enrollment, and a temporary browser profile. Keep the public services, signed feeds, existing devices and credentials separate.

## Developer workflow

1. Follow the [disposable Emocio_API_36 setup](beta3-local.md) on port 5582. Use the same checkout-local AVD directory and both loopback services. Generate the lab catalog with **6** in place of 5. Always start with a fresh directory for the feed. Rebuild the lab APK after regenerating the pin. Restart the UI server after changing browser assets.
2. Run the installation test from that guide. On a clean enrollment, execute the workspace check **before** the recovery check. It needs a registered test instance with no existing trusted browsers. Use only synthetic fixtures, no real account or provider. Keep session links out of logs, traces and captures.

```sh
python3 -I -B tools/runtime/check_guest.py build/runtime-feed
python3 -B tools/runtime/check-managed-recovery.py --disposable-avd --workspace
python3 -B tools/runtime/check-managed-recovery.py --disposable-avd
```

3. The first browser run checks Keystore isolation, private variable loading, reviewed project transfer, editing, a local commit and branch, an offline check, history after a reload, snapshot restore, sync and a disabled MCP template. It closes the guest cleanly. The second browser run tests trust across reboot, disconnection during sleep, revocation and disabled startup. Restore both radios and shut down only the disposable lab and its loopback listeners.
4. Run the [release candidate procedure](release-candidate.md). The rehearsal cannot be distributed. A real signing ceremony, public service activation, provider authentication, an authorized remote Git operation and physical phone checks are separate.

## User workflow

- [Project transfer, skills, sync and backup](portable.md)
- [File editing, Git, agents and background history](desk.md)

Use **Terminal → Studio → Project secrets** on Android. Save the exact project name and one uppercase `KEY=value` per line. Save replaces the complete set and protects the stored values with an Android Keystore key. Saving does not reload a running Linux session. Disconnect remote access, leave the values blank and select **Load** when you want them available. Select that project and use `emocio with-env COMMAND` for a trusted command. Git push settings are reserved for the reviewed Git operation. No project variables are injected automatically into agent sessions.

Anyone controlling the guest terminal can read loaded secrets. A Linux stop clears the temporary guest copy. Delete the Android copy with **Delete**. If guest removal cannot be confirmed, stop Linux. Running processes can retain previously supplied values. Keep active credentials out of uploads, terminal text, snapshots and support reports.

## Recorded results

On the disposable Emocio_API_36, both browser checks passed. A fresh profile was denied. Reconnecting after a network interruption kept the same shell and a single execution of the marker command with the screen asleep. Android revocation succeeded, and the service stayed stopped after the second reboot.

The isolated UI suite reported 32 tests and the host verified the saved shipping sample with six checks. Debug, InstallerLab and Release each passed 192 unit tests. Each lint run reported zero errors and three warnings about locale handling and storage estimates. The host suites passed 317 Python tests and 150 Node tests. The unsigned rehearsal checked 54 ARM64 ELF files for 16 KiB alignment and verified the APK checksum. These results do not establish performance on a phone or long-term uptime.
