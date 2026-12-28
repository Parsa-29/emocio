# Emocio runtime installer implementation plan

**Goal** — Launch the terminal with one tap from a small non-debuggable installer on the dedicated ARM64 emulator, without altering the primary app.

**Architecture** — Ship the Android native launcher and libraries in the APK. Verify a signed runtime catalog and stream resumable compressed guest images from the local lab. Keep mutable disks outside immutable version directories. Activate only after the guest reports readiness. Remote production builds require a configured HTTPS source and trusted public key.

**Tech stack** — Android SDK, Kotlin, JDK signature APIs, Python loopback test server, existing Gradle and JUnit.

1. Exercise missing artifact handling, catalog signature and schema, version monotonicity, mutable storage and interruption before implementation.
2. Add local feed tooling and resumable transport. Test exact Range behavior and invalid inputs.
3. Integrate the installer with RuntimeFiles, LocalRuntime, RuntimeService, DeviceReport and MainActivity. Preserve the bundled debug workflow.
4. Package a non-debuggable lab build separate from a release. Check APK contents, signatures, and that the test origin stays out of distribution builds.
5. Run unit tests, build, lint, connected tests and an interrupted then resumed synthetic installation. Confirm offline restart, workspace preservation, clean stop and no second download. Record any limitations.
