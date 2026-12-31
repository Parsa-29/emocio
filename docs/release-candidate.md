# Emocio Android release preparation

This is a local rehearsal. None of these commands change DNS or publish a release. The Android target, runtime catalog and enrolled device use three independent signing identities. Keep the catalog and APK signing keys offline. Android creates the device key in Keystore.

## Version and automated checks

Change only [version.properties](../version.properties) to set the Android version. Keep both lines in order. Use a numeric three-part version with an optional suffix such as `-beta.2`, and increase the positive Android version code for every release. The guest catalog has its own version. Beta 2 accepts signed catalog 3 or later for fresh installations. Beta 3 targets catalog 5 for live guest CPU samples and includes the catalog 4 Claude Code transfer fix. Beta 4 uses catalog 6 for the workspace channel. Beta 6 uses catalog 7 for guest CPU quotas and the Docker check. Before signing, run `python3 -I -B tools/runtime/check_guest.py build/v7` to verify the packaged terminal matches the current source. Existing catalog 2 installations can continue offline. Choose **Update Linux & start** to install the guest with optional dashboard metadata.

Run `sh tools/release.sh prepare` from the repository root. This writes a starter draft to `build/release-candidate/draft.md` with the expected tag, APK name and checksum name. It requires Python and no signing material. The draft is a checklist. Add the actual changes, limitations and verified devices before sharing.

### Automated rehearsal

Run `sh tools/release.sh candidate` on a Mac with cached inputs and the SDK on PATH. This builds the debug APK, creates a temporary catalog with a disposable lab identity, verifies the guest, then builds and checks the unsigned release variant against a reserved download address. Both builds run unit tests and lint. On success, `build/release-candidate` contains `Emocio-REHEARSAL-unsigned.apk`, its SHA-256 file and a draft for manual review. Check the exit status before using the results. Previous files may remain after a failure. Never sign or distribute a rehearsal. A distribution build requires a separate signed feed.

[Android checks](../.github/workflows/android.yml) runs on pull requests and manual dispatch. Ubuntu runs the portable workspace tests independently. The macOS job runs host and loopback tests plus the same rehearsal with `--ci` to allow dependency downloads on a fresh GitHub runner. A manual run adds the draft to the summary. The workflow has read-only permissions. Signing, releases, APK uploads and deployments stay with the operator.

### Update offers

On a compatible self-service release, open **Settings → Check for updates**. The optional daily check is off by default. When enabled, opening Emocio while Linux is stopped checks the public GitHub release list at most once a day, including betas. The app offers a version once automatically. Check manually to see it again or retry after a network error. Turn off the checkbox to disable future checks. Downloading still requires a tap. The app verifies the asset digest, package, version and current signing certificate before asking the user to open the Android installer. Lab and debug builds never run the automatic check.

Keep the signed feed, operator identities and distribution keys off CI. Prepare the unsigned release from a reviewed checkout on a trusted Mac with cached dependencies, then sign offline and verify on the same checkout. Android emulator checks and physical-device checks remain separate.

## Rehearse on the ARM64 emulator

Use JDK 17, Android SDK build-tools 36.0.0, Node 24+, Python 3.11+ and the cached Linux inputs described in [the installer guide](runtime-installer.md). Use a disposable data partition on the dedicated Emocio AVD. The connected suite uninstalls its isolated target. Avoid concurrent Gradle builds during VM tests.

1. Run the installer guide's isolated five cases. Verify that the interrupted transfer resumes at byte 4194304 and that the project marker survives without a download server. Keep the generated lab feed for the signing rehearsal.
2. Run the following checks from the repository root.

```sh
node --test tools/*.test.mjs tools/runtime/*.test.mjs tools/admin/*.test.mjs tools/web/client.test.mjs tools/sealed/*.test.mjs app/src/test/js/terminal.test.js
python3 -B -m unittest discover -s tools -p test_check_apk.py
./gradlew --offline :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew --offline -PisolatedChecks :app:connectedDebugAndroidTest
./gradlew --offline -PisolatedChecks -PhostedRelay :app:assembleDebug :app:assembleDebugAndroidTest
ANDROID_SERIAL=emulator-5580 sh tools/check-relay-avd.sh
sh tools/release.sh rehearse
```

The AVD harness maps a temporary loopback fixture via ADB. It simulates the TLS proxy headers, uses a synthetic invitation and accepts a signed open from the Android key. It checks the masked invitation dialog separately. The installer lab uses its own APK and loopback feed. Neither harness checks public DNS, public TLS, external accounts or a physical phone.

The rehearsal builds the physical target, enables the production relay configuration, pins a test runtime key and uses a reserved download address. It signs with the SDK debug certificate, verifies the APK signatures and writes a checksum under build/release-candidate. Never distribute or install Emocio-REHEARSAL.apk on a phone. It cannot fetch Linux. The self-service beta also permits the dedicated API 36 ARM64 emulator.

## Prepare a distribution build separately

1. Prepare and independently sign catalog 7 using the [signing guide](../tools/signing/README.md). Keep the older signed feeds immutable. A disposable lab catalog cannot be promoted to a distribution feed.
2. Set RUNTIME_FEED to the signed version 7 directory and RUNTIME_PUBLIC_KEY to the independently verified Base64 DER public key. Keep all lab and distribution keys distinct. Use `sh tools/release.sh check-feed` to verify the pin, catalog version, signature and packed images without a build. Run `sh tools/release.sh build`. The script checks the feed, builds the thin APK, runs lint and checks ARM64 alignment, application ID, endpoint configuration and resources. Keep the exact Emocio-unsigned.apk for comparison.
3. Use the versioned APK filename from the draft. Have the offline APK signer sign that exact file with apksigner using v2/v3, without changing ZIP entries. Set APK_CERT_SHA256 to the expected lowercase certificate digest from the trusted release record. Run `sh tools/release.sh verify /absolute/path/to/signed.apk` in the same workspace. This compares every ZIP entry with the unsigned build, verifies the signature and pin and checks the checksum. Preserve the signing identity and increment versionCode before a subsequent published update.
4. Test the actual signed APK on an approved ARM64 phone before distribution. Check the first download, repair, interrupted update, preserved projects, pairing, disconnection and Stop. Server activation, release keys, real-device checks and publication remain separate operations.

## Services and enrollment

Use the [managed registry and installer](../tools/admin/README.md) for this beta. Preserve all earlier signed feeds, the existing SQLite registry and the two original pilot identities. The standalone origin and static pilot server are unsuitable for the invitation-based release.

An invitation binds the Android public identity on first use. The device signs each installer read and relay open. Revocation ends relay access and blocks new downloads. It leaves local files and installed Linux intact. Keep the trusted browser origin separate from the relay. Never record invitations, pairing links or session headers in release logs.
