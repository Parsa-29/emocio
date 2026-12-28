# Emocio release candidate implementation plan

**Goal** Exercise the installer, APK signing and hosted relay locally on the dedicated ARM64 AVD without publishing credentials or artifacts.

**Architecture** Keep the guest catalog and Android signatures independent. Validate immutable files before serving behind HTTPS. Use existing Android Keystore and hosted challenge authentication for each enrolled device. Keep debug, local test and release identities separate.

**Stack** Kotlin, Gradle, JDK 17, Node built-ins, Android SDK.

- [x] Installer. Test tools/runtime/origin.test.mjs against a signed catalog, tampered object and range requests. Implement tools/runtime/origin.mjs. Test resume estimates in DownloadRateTest.kt and wire RuntimeFeed, LocalRuntime and MainActivity. Run node --test tools/runtime/*.test.mjs, :app:testDebugUnitTest and tools/runtime/check-installer.sh. Require retry, offline boot and persistent data.
- [x] APK. Test tools/check-apk.py on the thin package, reject a debug identity for distribution. Implement tools/release.sh with an offline rehearsal, external production signer and certificate pin. Verify with apksigner and compare SHA-256. Never install the physical target on an emulator.
- [x] Relay. Test independent registrations and revocation in tools/sealed-relay.test.mjs. Wire production origins, Android setup and server-side multi-device routing. Verify loopback HTTP behind simulated HTTPS proxy headers, sealed browser tests, the isolated Android UI, debug and release lint. No live changes or external accounts.
