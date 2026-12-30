# Emocio Android release preparation

This is a local rehearsal. None of these commands change DNS or publish a release. The Android target, runtime catalog and enrolled device use three independent signing identities. Keep the catalog and APK signing keys offline. Android creates the device key in Keystore.

## Version and automated checks

Change only [version.properties](../version.properties) to set the Android version. Keep both lines in order. Use a numeric three-part version with an optional suffix such as `-beta.2`, and increase the positive Android version code for every release. The guest catalog has its own version. Beta 2 accepts signed catalog 3 or later for fresh installations. Beta 3 targets catalog 5 for live guest CPU samples and includes the catalog 4 Claude Code transfer fix. Before signing, run `python3 -I -B tools/runtime/check_guest.py build/v5` to verify the packaged terminal matches the current source. Existing catalog 2 installations can continue offline. Choose **Update Linux & start** to install the guest with optional dashboard metadata.

Run `sh tools/release.sh prepare` from the repository root. This writes a starter draft to `build/release-candidate/draft.md` with the expected tag, APK name and checksum name. It requires Python and no signing material. The draft is a checklist. Add the actual changes, limitations and verified devices before sharing.

[Android checks](../.github/workflows/android.yml) runs on GitHub-hosted macOS for pull requests and manual runs. It exercises host and loopback tests, builds the debug APK, compiles the release-only update provider, runs unit tests and lint for both variants, and checks the packaged debug ARM64 libraries. A fresh runner downloads SDK components, Gradle inputs and the pinned guest archives. A manual run also puts the draft in the job summary. The workflow has read-only repository permissions and no release secrets. It does not upload APKs, create tags, publish releases or deploy services.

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

1. Prepare and independently sign catalog 5 using the [signing guide](../tools/signing/README.md). Keep the older signed feeds immutable. A disposable lab catalog cannot be promoted to a distribution feed.
2. Set RUNTIME_FEED to the signed version 5 directory and RUNTIME_PUBLIC_KEY to the independently verified Base64 DER public key. Keep all lab and distribution keys distinct. Use `sh tools/release.sh check-feed` to verify the pin, catalog version, signature and packed images without a build. Run `sh tools/release.sh build`. The script checks the feed, builds the thin APK, runs lint and checks ARM64 alignment, application ID, endpoint configuration and resources. Keep the exact Emocio-unsigned.apk for comparison.
3. Use the versioned APK filename from the draft. Have the offline APK signer sign that exact file with apksigner using v2/v3, without changing ZIP entries. Set APK_CERT_SHA256 to the expected lowercase certificate digest from the trusted release record. Run `sh tools/release.sh verify /absolute/path/to/signed.apk` in the same workspace. This compares every ZIP entry with the unsigned build, verifies the signature and pin and checks the checksum. Preserve the signing identity and increment versionCode before a subsequent published update.
4. Test the actual signed APK on an approved ARM64 phone before distribution. Check the first download, repair, interrupted update, preserved projects, pairing, disconnection and Stop. Server activation, release keys, real-device checks and publication remain separate operations.

## Services and enrollment

Use the [managed registry and installer](../tools/admin/README.md) for this beta. Preserve all five signed feeds, the existing SQLite registry and the two original pilot identities. The standalone origin and static pilot server are unsuitable for the invitation-based release.

An invitation binds the Android public identity on first use. The device signs each installer read and relay open. Revocation ends relay access and blocks new downloads. It leaves local files and installed Linux intact. Keep the trusted browser origin separate from the relay. Never record invitations, pairing links or session headers in release logs.
