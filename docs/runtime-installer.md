# One-tap Linux setup

The installer starts a local ARM64 Linux terminal. Select **Set up my server**
once and leave the app open to enter the terminal on readiness. An optional
Android notification permission prompt can appear on phones. Signing in to
agents and granting access to private repositories are separate user actions.
The Git, Docker and Codex exercise uses its own disk. A successful exercise
does not establish a provider session or run a model.

## Build the local test

Use the [Android build prerequisites](../README.md) and the dedicated API 36
ARM64 emulator. The existing runtime packaging step needs the local Linux
build inputs on the build machine. A small APK saves client download size
for updates. It still needs the runtime artifacts on the build machine.

    ./gradlew --offline :app:packageRuntime
    java tools/runtime/Catalog.java build/one-tap/assets/runtime build/runtime-feed 1 --lab
    python3 -B tools/runtime/serve.py build/runtime-feed --interrupt-once

Keep that server running. Use a fresh output directory for catalog generation.
Keep the same feed and public key across installation attempts. In another
terminal run the following from the project root.

    ./gradlew --offline -PinstallerLabTests :app:assembleInstallerLab :app:assembleInstallerLabAndroidTest
    ANDROID_SERIAL=emulator-5580 sh tools/runtime/check-installer.sh

The check expects a fresh disposable dev.emocio.installerlab package. It
never clears a disk. It checks the introductory action, a 4 MiB interrupted
download, continuation, opening a terminal, Git, Python, Codex CLI, stopping
Linux, a project marker after restart without the feed, and the isolated
Git, Docker and Codex checks. Check the server output for a 206 response at
offset 4194304. The test removes its ADB port mapping on exit. Removing that
mapping simulates loss of the feed only. No public server is required.
The lab uses debug signing and permits HTTP only on loopback. Do not
distribute this APK.

## Installation and updates

The APK includes the native launcher and libraries. The [feed](../tools/runtime/README.md)
provides a signed versioned catalog and immutable gzip objects. The worker
checks the catalog with the pinned public key, resumes partial transfers
from private storage, checks their length and SHA-256, then streams each
expanded image into a temporary file and verifies it again before use.
Budget space for one packed image alongside its expanded data plus a
192 MiB reserve. Updates need room for the existing and candidate systems.
The system image and writable project disks occupy separate paths.

Normal restarts verify the installed catalog and immutable files locally.
Missing or damaged system files require the feed to repair. A missing
previously initialized project disk stops setup instead of creating an
empty replacement. Back up project data separately before removing the app.
Uninstalling removes app-private data.

**Update Linux & start** stages a newer version and changes the active
record only after Linux reports readiness. A failed update leaves the old
system selected. Retry continues the update. Starting the installed version
uses its saved catalog. This protects the system selection only. It does
not snapshot the project's writable disk or revert edits made inside Linux.
There is no automatic migration between incompatible disk layouts.

## Release configuration

For the integrated runtime origin, APK signing checks and invitation-based relay,
follow the [release candidate guide](release-candidate.md).

The default release includes the guest. To build the smaller release,
supply the production HTTPS base ending in a slash and the pinned public
key as described in the feed guide.

    ./gradlew --offline :app:assembleRelease -PruntimeBase="$RUNTIME_BASE" -PruntimeKey="$RUNTIME_PUBLIC_KEY"

The distribution build targets ARM64 phones on Android 14 through 16 and
excludes emulator settings. Phone compatibility, Android app signing,
production feed signing, hosting, updates across real devices and sustained
operation are separate release checks. Do not use an ephemeral lab key for
distribution. No signing credentials are stored in the repository.

## Local validation on 2026-12-28

On the dedicated API 36 emulator the final isolated test passed all five cases. The
signed test APK was 16,596,348 bytes. The unsigned HTTPS packaging check
produced a 16,591,240-byte APK with an intentionally nonresolving example
origin and test public key. Neither small APK included any guest images.
The bundled debug APK was 357,595,929 bytes.

The lab transferred about 323 MiB for initial terminal setup. After a forced
interruption the server returned HTTP 206 at byte 4,194,304. The final run
reached READY in 143.4 s from retry and in 12.0 s after disconnecting the
feed. Both sessions unmounted cleanly. The separate check reached READY
with Git, Docker 28.3.3 and Codex CLI 0.180.0. No model turn was sent.
An earlier run timed out on a heavily loaded host. Run the VM checks
separately from Gradle builds. These measurements are emulator observations
only. They are not phone benchmarks or continuous availability tests.
