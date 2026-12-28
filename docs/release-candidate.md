# Emocio 0.1.0 release candidate

This is a local rehearsal. None of these commands change DNS or publish a release. The Android target, runtime catalog and enrolled device use three independent signing identities. Keep the catalog and APK signing keys offline. Android creates the device key in Keystore.

## Rehearse on the ARM64 emulator

Use JDK 17, Android SDK build-tools 36.0.0, Node 24+, Python 3.11+ and the cached Linux inputs described in [the installer guide](runtime-installer.md). Use a disposable data partition on the dedicated Emocio AVD. The connected suite uninstalls its isolated target. Avoid concurrent Gradle builds during VM tests.

1. Run the installer guide's isolated five cases. Verify that the interrupted transfer resumes at byte 4194304 and that the project marker survives without a download server. Keep the generated lab feed for the signing rehearsal.
2. Run the following checks from the repository root.

```sh
node --test tools/*.test.mjs tools/runtime/*.test.mjs tools/web/client.test.mjs tools/sealed/*.test.mjs app/src/test/js/terminal.test.js
python3 -B -m unittest discover -s tools -p test_check_apk.py
./gradlew --offline :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew --offline -PisolatedChecks :app:connectedDebugAndroidTest
./gradlew --offline -PisolatedChecks -PhostedRelay :app:assembleDebug :app:assembleDebugAndroidTest
ANDROID_SERIAL=emulator-5580 sh tools/check-relay-avd.sh
sh tools/release.sh rehearse
```

The AVD harness maps a temporary loopback fixture via ADB. It simulates the TLS proxy headers, uses a synthetic invitation and accepts a signed open from the Android key. It checks the masked invitation dialog separately. The installer lab uses its own APK and loopback feed. Neither harness checks public DNS, public TLS, external accounts or a physical phone.

The rehearsal builds the physical target, enables the production relay configuration, pins a test runtime key and uses a reserved download address. It signs with the SDK debug certificate, verifies the APK signatures and writes a checksum under build/release-candidate. Never distribute or install Emocio-REHEARSAL.apk on a phone. It cannot fetch Linux. The phone build rejects emulators by design.

## Prepare a distribution build separately

1. Generate a new immutable directory with Catalog.java --unsigned as described in [runtime signing](../tools/runtime/README.md). Use a monotonically increasing version. Review the images and manifests. Obtain the detached signature from the offline signer. Use single-line standard Base64 for catalog.sig.
2. Set RUNTIME_FEED to the signed directory and RUNTIME_PUBLIC_KEY to the independently verified Base64 DER public key. Keep all lab and distribution keys distinct. Run `sh tools/release.sh build`. The script checks the feed, builds the thin APK, runs lint and checks ARM64 alignment, application ID, endpoint configuration and resources. Keep the exact Emocio-unsigned.apk for comparison.
3. Have the offline APK signer sign that exact file with apksigner using v2/v3, without changing ZIP entries. Set APK_CERT_SHA256 to the expected lowercase certificate digest from the trusted release record. Run `sh tools/release.sh verify /absolute/path/to/signed.apk` in the same workspace. This compares every ZIP entry with the unsigned build, verifies the signature and pin and checks the checksum. Preserve the signing identity and increment versionCode before a subsequent published update.
4. Test the actual signed APK on an approved ARM64 phone before distribution. Check the first download, repair, interrupted update, preserved projects, pairing, disconnection and Stop. Server activation, release keys, real-device checks and publication remain separate operations.

## Services and enrollment

| External HTTPS host | Private loopback port | Process |
| --- | --- | --- |
| download.emocio.dev | 18792 | node tools/runtime/origin.mjs /srv/runtime/1 /srv/runtime/2 |
| app.emocio.dev | 19447 | node tools/production-ui.mjs |
| relay.emocio.dev | 19445 | node tools/production-relay.mjs /srv/registrations /etc/emocio/grants.json |

Use separate TLS identities and isolate the trusted browser process from the relay. Only a trusted local proxy should reach these listeners. Preserve Host, replace X-Forwarded-Proto with https, disable buffering on the relay, allow long responses, enforce request limits and avoid recording authorization headers, request bodies, links or pairing data. The UI and relay expose /healthz. Check public TLS and encrypted browser pairing separately after an approved deployment.

Mount runtime directories read-only. Set RUNTIME_PUBLIC_KEY independently. List retained versions oldest first. The process verifies all signatures and packed object digests before listening. The newest catalog is current. Older objects stay reachable for repair. Preserve byte ranges, disable transformations and never cache the catalog or signature. A short mismatch across a cutover can be retried.

Use one relay process per private writable registration directory. Supply a JSON array of up to 128 operator-approved invitations. For each invitation generate 32 random bytes offline, encode as unpadded Base64URL and deliver the 43-character code privately. Store only an object with sha256 (lowercase hex SHA-256 of the encoded ASCII string) and expires (Unix time in milliseconds). Protect the grants file against modification. Do not commit live grants. An empty array admits no devices.

1. In the running terminal's server controls, choose **Register this device** and paste the invitation. Android sends the public routing ID and public SPKI using the invitation as a bearer credential to the fixed HTTPS enrollment endpoint. It never uploads the private key. Retrying with the identical identity is idempotent.
2. Choose **Encrypted relay** and scan the short-lived QR in a trusted browser. This hosted mode allows one active session per device. It retains the existing eight-hour cap and 15-minute reconnect window. Trusted-device login and automatic boot remain separate lab features.
3. Expiry limits initial redemption. To revoke a device, remove its grant and restart the relay. This disconnects all active sessions. Preserve the private registry across restarts and never recycle an invitation. Only registered public identities are reloaded. Horizontal scaling, self-service account management and uninterrupted revocation are outside this single-instance setup.
