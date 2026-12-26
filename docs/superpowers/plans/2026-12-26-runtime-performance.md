# Runtime performance and background service implementation plan

**Goal** — Keep a user-started Linux session usable while the activity is hidden and measure the contribution of the emulator to slow input and rendering.

**Architecture** — An unexported, debug-only Android foreground service owns one session. Notification Stop must use the normal guest shutdown. Hold a bounded CPU wake lock during work and release it at idle and on shutdown. Keep all credentials outside notification and test output.

**Tools** — Existing Kotlin, Android SDK 36, Python, Git and dedicated Emocio_API_36. Preserve the primary app and its disk.

- [x] Compare the same scroll pattern where possible with Linux on and off under software and host graphics. Record load, frame count, percentiles and invalid runs.
- [x] Write failing tests for service lifecycle policy, active work, UI coalescing, and guest idle wait behavior.
- [x] Implement RuntimeService, LocalRuntime, debug manifest, notifications and UI permission handling. Use a non-sticky service with no boot receiver or task retry.
- [x] Remove redundant MainActivity / ProjectsActivity work and avoid unnecessary session.py wakeups while idle.
- [x] Run Gradle build, tests, lint, isolated instrumentation, guest tests and both sample checks. Check the in-app session on Home and screen off, notification, graceful Stop, process exit and restart. Preserve the signed-out workspace commit and document limits.
