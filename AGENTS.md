# Emocio development

Use the project README for setup. Work on a feature branch, write a failing test first and keep this prototype local. Get approval for new dependencies, remote writes and pushes.

Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` and `python3 -I -B lab/test_verify.py -v`. For storage and UI changes run `./gradlew :app:connectedDebugAndroidTest` on a dedicated emulator and exercise the UI. Validate the saved file with `tools/check-sample.sh <emulator-serial>`.

The APK uses the single fixture in `lab/checkout`. Keep the verifier outside the APK. The file content is the source of truth for recovery. Compare exact bytes before treating a change as applied. Report device checks, local sample results, host verification and actual agent support separately. Never include emulator runs in physical compatibility reports.

For the optional ARM64 emulator lab, run `python3 -B -m unittest discover -s lab/linux` and follow [lab/linux/README.md](lab/linux/README.md) on Emocio_API_36 only. Keep the guest offline. A Codex handshake alone does not verify a model turn.

For the one-tap flow use the debug APK on the ARM64 Emocio_API_36 emulator. Verify a fresh install, the app UID, the live Docker and Codex checks, Stop and restart. Never use a shell-launched VM or an imported summary as evidence of in-app startup. Keep guest disks and packaged binaries under ignored build directories.
