# Emocio 0.1.0-beta.5 local rehearsal

Version code 6. Keep the published beta.4 and production services unchanged. This build uses the same guest interface as Catalog 6.

## Changes to try

1. **Getting started** follows the current device check, registration, installation and agent state in English or Georgian. A saved credential is a hint. Check the account with the provider before starting a task.
2. **Recovery** consumes a local marker at most once on foreground launch, within 24 hours of the checkpoint on the same Android boot. The terminal disk must still match when one existed. Interrupted setup must also have a matching pending operation. Stop inside Emocio or from its notification to cancel recovery. Android force-stop can look like process loss on the next manual launch. No terminal input, task, browser control or login command is replayed. Always-on retains its own opt-in.
3. **Resources** uses at most one core and 1 GiB of guest RAM on the next launch under thermal, battery, RAM or disk pressure. The installer budgets 192 MiB of extra free space. Running Linux jobs keep their original resource allocation.
4. **Manage agent** opens reviewed actions for the detected Claude Code or Codex installation. Finish an active agent and disconnect remote access before using the local controls.
5. **[Move workspace](../tools/migration/README.md)** prepares a reviewed local copy. Choose a single project. Review the staged text, remove the copy after verification and keep credentials out of it. The Mac helper uses a private, unencrypted directory.
6. **Dashboard** opens files, activity and Mac import. Compare the digest on both ends. Receive the project before sending optional skills. The assistant transfer has separate approval and requires review in Linux. MCP templates arrive disabled.
7. **Update center** links to the existing app check, the signed Linux and Codex installer and a local Claude update preview. Finish your work before updating. Updating Claude uses the configured Alpine repository and requires network access.
8. **Diagnostics** prioritizes storage, temperature and other blockers over retry. It can open Android settings. It does not clear files, change permissions or replay model prompts.
9. **Access boundaries** cover private variable delivery, device identity, project separation and Keystore access. Treat an approved terminal user as having access to any loaded project variables.
10. **Rehearsal** runs on a disposable emulator. Do not interpret this as phone compatibility or a long-duration stability result.

## Local prerequisites

Use the ARM64 API 36 setup from [beta.3](beta3-local.md), Android SDK build tools 36.0.0, JDK 17, offline build dependencies, Python with Playwright, Chrome and Node. Use a fresh headless Emocio_API_36 on port 5582 with its data image inside this checkout. No user accounts, primary applications, previous test packages, existing reverse mappings, PIN or browser recording. Leave the loopback ports free. Run the following from the worktree root with new feed directories.

```sh
export ANDROID_SERIAL=emulator-5582
export ANDROID_AVD_HOME="$PWD/build/beta3-qa/avd"
./gradlew --offline :app:packageRuntime
java tools/runtime/Catalog.java build/one-tap/assets/runtime build/runtime-feed 6 --lab
python3 -Bu tools/runtime/local_journey.py --disposable-avd --full
```

The runner validates the emulator process and open disk, checks each package ID and builds each variant just before use. A failed stage stops the suite. Use a fresh disposable AVD to repeat it. It never resets an existing installation. The managed exercise temporarily changes the test AVD's network state, reboots it twice and revokes its synthetic browser approval. The final foreground check interrupts only the enrollment lab application created by this run. Stop the disposable emulator after testing.

To troubleshoot one stage after building its APKs, replace `--full` with `--ui` (isolatedChecks), `--onboarding` (installerLabTests, enrollmentLab and selfServiceLab), or `--managed` (installerLabTests and enrollmentLab). The self-service check uses simulated agent states. The managed exercise boots the real guest and uses a local registration. It does not install from a public feed or call a model.

Use `--disposable-avd --recovery` with fresh enrollment-lab packages to repeat the reboot, network, foreground and offline checks independently of workspace transfer. The script refuses an installed enrollment target. During debugging, keep the enrollment fixture live until that part of the test ends. If Android System UI blocks the emulator, inspect the foreground window and let Android recover before retrying. Never approve a pairing request on the basis of a timeout.

## Local observations

The UI, onboarding, managed workspace and recovery stages were run separately. In the first reboot run, a combined 180-second timeout expired before guest readiness. The check now observes the specific Emocio service before measuring the Linux startup budget. A later run required selecting Wait on an Android System UI dialog on the disposable emulator. Keep this an attended test until the emulator is stable.

The final recovery run observed the service at 60.1 seconds and connected at 100 seconds from the start of browser attachment after reboot. These are cumulative times for a single run. A new browser profile was denied. The trusted browser returned after both radios were disabled and re-enabled during sleep. The shell ID was unchanged and the marker occurred once. Stop disabled unattended boot and Android revoked the trust. After interrupting the test process, reopening the app recovered the installed guest. An explicit Stop prevented a second recovery. A separate offline boot found the original marker.

Use `--disposable-avd --registration` with the same build prerequisites for a short registration rehearsal. This boots the guest and tests the identity and registration against a temporary loopback service. The full runner also requests the screen-off socket and interrupted-VM scenarios explicitly. An assumption failure in any of the four focused checks fails that stage.

### Verification record

- Standard debug and enrollment lab builds each passed 211 JVM tests. Lint reported zero errors and three warnings per build. Two concern storage estimates and one concerns language splits in app bundles.
- The isolated instrumentation run reported 31 passes and four conditional skips. All four were exercised separately in their required modes. The bilingual onboarding check, installer, managed browser, offline disk marker and six shipping checks also passed.
- The Python suites passed 326 tests including the final 16 runtime checks. Node passed 154 tests. These are per-suite results, with focused reruns counted once.
- The measured VM failure recovered in about 26 seconds including backoff. The next explicit Stop cancelled another retry. Recovery opens a new shell. External provider sessions, an actual Claude upgrade, physical battery behavior and a full unattended run remain unverified.
