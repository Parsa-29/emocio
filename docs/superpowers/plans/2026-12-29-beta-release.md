# Emocio beta implementation plan

**Goal** — Release v0.1.0-beta.1 with one invitation per new device, preserving the two existing pilot installations and revocations.

**Architecture** — Keep Android's signing identity and signed feed v1 intact. Serve a second signed catalog on the same origin. The relay owns registration and authorizes installer requests. Both services fail closed. The landing page links to the immutable versioned GitHub asset.

**Stack** — Kotlin, Gradle, Alpine, Node, SQLite, Coolify, Next.js.

- In tools/admin/managed.test.mjs and installer.test.mjs exercise an existing registry, missing data and revocation. Update managed.mjs, installer.mjs and package.mjs. Run node --test tools/admin/*.test.mjs and the admin UI checks.
- In app/build.gradle, tools/check-apk.py and tools/release.sh verify the beta version, enrollment and production endpoints. Run the Android build, tests and lint. Verify catalog 2 with tools/runtime/origin.mjs and the signed APK with tools/release.sh verify.
- Keep the live data volume, preserve a verified SQLite snapshot before schema changes and stage signed files without touching v1. Check both protected services and run the actual release on the designated emulator. Check a restart and both login previews without submitting account tasks.
- Verify the diff excludes keys, databases, operator identities and test downloads. Review the PR, merge to main, then publish the reviewed APK and checksum as a prerelease. Verify the downloaded bytes. Publish the website link and confirm it resolves to the same APK. If a check fails, keep access gated and correct it before distribution.
