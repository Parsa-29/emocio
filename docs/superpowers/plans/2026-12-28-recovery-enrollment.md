# Signing backup and local device registration

**Goal** Recover both signing identities independently and register one emulator with both local services from a single invitation.

**Scope** Use the existing rc worktree. Keep the hosted config, deployed APK, Android pilot data, production signing files and existing Keychain entries unchanged. No GitHub changes.

- [x] Test tools/signing/EmocioBackup.swift with disposable keys first. Reject overwrite, corruption, wrong keys and restore over an existing installation.
- [x] Use CryptoKit authenticated encryption, private files and a separate macOS Keychain recovery item. Verify restored Android and catalog signatures against original public pins. Record recovery procedure and limits of same-machine storage.
- [x] Reuse tools/production-relay.mjs invitation persistence for joint local authorization. Add tests for expiry, retry, restart, revocation, unknown identity and signed downloads. Keep registration opt-in.
- [x] Wire RelayEnrollment and the installer to the same Android Keystore identity. Use the isolated test package with loopback fixtures on the named Emocio AVD. Verify both services without exposing invitation or private key.
- [x] Run signing tests, Node tests, Python tests, Android build, unit tests, lint, isolated instrumented tests and actual local enrollment. Review changes and report any skipped cases.


## Verification

- Synthetic backup, interrupted publication and restore, wrong key, conflict, tampering, and no-overwrite checks passed. Reopened the actual protected archive with the v2 tool and verified both proofs against the original pins. No live restore or off-machine copy.
- The enrollment lab ran the full installer, a signed relay open, and a disconnected disk restart. The two listeners were removed. Device registration persisted across a service restart in the Node test. No hosted change or browser session.
- Debug build, lint, 148 Android unit tests, 116 Node tests and 16 Python tests passed. The connected suite reported four skipped scenarios. The separate relay suite passed both skipped enrollment checks and the prompt test. Sleep and forced-crash tests were outside this run.
