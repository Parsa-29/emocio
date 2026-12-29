# Emocio runtime feed

## Local ARM64 emulator

Use JDK 17 and Python 3.11+. Start with the packaged runtime produced by
[the Linux build](../../lab/linux/APP.md). Keep the feed and binaries under
ignored build directories. From the repository root run

    java tools/runtime/Catalog.java build/one-tap/assets/runtime build/runtime-feed 1 --lab
    python3 -B tools/runtime/serve.py build/runtime-feed --interrupt-once

The destination must be new. The generator checks both manifests, verifies
each gzip image against its declared length and SHA-256, then publishes the
staged directory. Both packed and uncompressed sizes must fit the client's
2 GiB per-file limit. The version is a positive signed 64-bit decimal integer.

Each lab run creates a fresh temporary P-256 signing key in memory. Pin the
trimmed Base64 value in public.txt in the isolated test build. Keep this feed
for retries and offline restarts. Regenerating it produces a different trust
anchor even at the same version.

The lab server listens only on 127.0.0.1:18791. The dedicated lab APK uses
ADB reverse on this port to reach the host loopback. Only the two catalog files and the five .acimg
files are accessible. The optional --interrupt-once switch truncates the
first full Linux image transfer at 4 MiB. On retry expect a 206 response
with a nonzero offset. The server handles a single byte range starting at an
explicit offset. End it with Ctrl+C. Never expose this HTTP test server publicly.

Run the synthetic suite with

    python3 -B -m unittest discover -s tools/runtime -v

It compiles the generator with warnings as errors, uses OpenSSL to check
the lab signature independently, and exercises a disposable loopback port.

## Detached release signing

Use --unsigned in place of --lab and choose a new version and directory.
Review the source manifests and built images before authorizing a release.
Transfer catalog.txt unchanged to the offline signing system. Its ASCII
bytes include a final LF. The header is emocio-1 followed by a space and
the version. Each of the next five lines uses this space-separated format

    NAME PLAIN_BYTES PLAIN_SHA256 PACKED_BYTES PACKED_SHA256 ALLOCATED_BYTES

Digests are lowercase hex. Allocation estimates count nonzero 256 KiB
blocks and the final block at its actual length, including an all-zero tail.
The generator reads NAME.acimg and publishes PACKED_SHA256.NAME.acimg.
Keep older objects reachable for repair and first use of another disk. Publish
all objects before replacing the signed catalog and signature together.

Have the release signer sign the exact catalog bytes using ECDSA P-256 and
SHA-256. Encode its ASN.1 DER signature in standard Base64 on one line as
catalog.sig. Pin the matching public key separately in the client as Base64
of X.509 SubjectPublicKeyInfo DER. Verify the signature with that pinned
key before distribution. Keep private keys on the signer. Serve only
catalog.txt, catalog.sig and the five packed images over HTTPS with byte
ranges enabled and no content transformation. Keep each published version
immutable.

## Joint enrollment on the Emocio emulator

Run this in the Emocio worktree with the existing signed test feed in `build/runtime-feed`, the Android SDK on PATH, and only the intended AVD selected. The check requires a fresh `dev.emocio.enrollmentlab` installation. It refuses to clear existing data. The deployed pilot uses `dev.emocio.pilotavd` and keeps its own Android Keystore identity.

```sh
./gradlew --offline -PinstallerLabTests -PenrollmentLab :app:assembleInstallerLab :app:assembleInstallerLabAndroidTest :app:lintInstallerLab
ANDROID_SERIAL=emulator-5580 bash tools/runtime/check-enrollment.sh
```

The first setup action asks for one invitation. The test fills the protected prompt with a fresh, single-use fixture. Registration stores a public routing ID and P-256 public key. Only a non-secret receipt stays in the app alongside the device identity. Every online read and relay open still needs a fresh device signature. Repeating the same registration after a lost response returns success for the original device. A second identity cannot reuse that invitation.

The fixture exposes two temporary loopback listeners via ADB reverse. The test uses the real Linux installer, opens a relay session with that same identity, removes both routes and verifies local restart. The fixture deletes its temporary registry on exit. Its invitation endpoint is test-only. Never expose it externally. The standalone app can still start the installed local disk after the fixture exits. Hosted pairing is outside this test.

For a standalone deployment, `enrolledServices` in `enrollment.mjs` creates two listeners in one process sharing the relay registry. Use a private directory, a verified feed, and explicit grants containing only the SHA-256 digest of each random invitation and its expiration in Unix milliseconds. Removing a grant and restarting both listeners revokes the registration. Keep the authorization headers, routing ID, host, range and original HTTPS scheme intact at the proxy. No invitation endpoint for issuing codes is exposed by this library.

The optional `-PdeviceEnrollment` build flag requires a paired backend. Existing single-device Dockerfiles and the signed phone APK do not enable this mode. Do not switch on one side alone.

The hosted emulator pilot uses the [managed registry and operator panel](../admin/README.md). Its installer supports both the existing pilot and the separately provisioned test app.

## Self-service onboarding on the isolated Emocio emulator

Use the designated `AgentCheck_API_36` or renamed `Emocio_API_36` on port 5580. This option builds `dev.emocio.onboardinglab` only. It does not enable open enrollment in the hosted pilot or release APK. Use a fresh app target and the current local ARM64 guest. Keep the matching unsigned development assets, lab feed and test build together. Never replace the pin of an existing installation.

```sh
./gradlew --offline :app:packageRuntime
# Run the next command only for a new feed directory.
java tools/runtime/Catalog.java build/one-tap/assets/runtime build/onboarding-feed 1 --lab
./gradlew --offline -PinstallerLabTests -PenrollmentLab -PselfServiceLab :app:assembleInstallerLab :app:assembleInstallerLabAndroidTest :app:testInstallerLabUnitTest :app:lintInstallerLab
python3 -B tools/runtime/onboarding-panel.py --check
ANDROID_SERIAL=emulator-5580 bash tools/runtime/check-enrollment.sh --self-service
```

For a manual run on a fresh target replace `--self-service` with `--panel`. The private Chromium window requires the existing Playwright installation. Choose **Invite new device**, copy the temporary code into the app and press **Install Emocio**. Keep the operator window open until the installation finishes. Close the window to discard the local test registry. The operator listener runs separately on a random loopback port. Only the enrollment and download ports are forwarded. The manual run disables the synthetic invitation endpoint.

An invitation expires after ten minutes. Its first valid claim binds the device ID and public key. An identical claim can recover a lost response until expiry. The lab permits 16 pending invitations and 32 distinct identities. A device still needs its Android Keystore signature to use the installer and relay. Local test data disappears with the registry, so a new test session cannot authorize an earlier installation.

The automated exercise submits a malformed value first, registers once, interrupts a signed download at 4 MiB, resumes with a range request and checks both installed CLI versions. Relay access is checked immediately after enrollment. The test previews both login commands without sending them, removes both port mappings and starts Linux again. The guest uses the existing HTTPS package tunnel for Claude Code. An early failure gets one package retry within a shared ten-minute limit for Claude Code on the emulator. If this times out, restart from the saved Linux disk without another invitation. Stop waits for package activity to finish and for a clean disk unmount. Credentials and model usage are outside this exercise.
