# Trusted Devices implementation plan

**Goal** — Reconnect the same approved lab browser after a clean Linux restart. Android can revoke it even offline.

**Architecture** — Keep the hosted protocol unchanged. During QR pairing, send a browser-generated 32-byte enrollment request inside the authenticated stream. Compare its fingerprint on both displays, require Android approval and store a separate HMAC key per profile. Each offer has a fresh nonce, one-time ticket digests, separate session keys and a single winning slot.

**Tech stack** — Kotlin, Android Keystore, Web Crypto, IndexedDB and the local Node relay, using existing dependencies.

- [x] In `app/src/test/java/dev/emocio/SealedTerminalTest.kt`, assert lost or expired approvals fail, the wrong slot cannot receive replay and controls never reach the PTY. Extend `app/src/main/java/dev/emocio/{SealedTerminal,SealedCrypto,LocalRuntime}.kt`. Stop the old endpoint before revocation, including a startup race.
- [x] In `app/src/androidTest/java/dev/emocio/TrustedDevicesAndroidTest.kt`, test approval and removal in the isolated app. Implement `app/src/main/java/dev/emocio/{TrustedDevices,MainActivity}.kt` plus English and Georgian labels. Run `./gradlew --offline -PremoteLab -PisolatedChecks :app:connectedDebugAndroidTest`.
- [x] In `tools/sealed-relay.test.mjs` and `tools/sealed/client.test.mjs`, cover fresh claims and stale sessions. Update `tools/sealed-relay.mjs`, `tools/sealed/{client.js,index.html,sealed.css}`. Run `node --test tools/*.test.mjs tools/web/client.test.mjs tools/sealed/*.test.mjs app/src/test/js/terminal.test.js`.
- [x] Run the repository build, lint and verification gates. In the loopback lab only, compare fingerprints, close Chrome, stop and restart Linux, reconnect without a new QR, then revoke and check refusal with a new offer. Test a blank profile and offline removal. No credential-bearing artifacts or account tasks.
