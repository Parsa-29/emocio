# Emocio Android design implementation plan

Use the existing isolated runtime-installer checkout. Keep the installed package, disks, provider consent and old AVD identifier intact.

- [x] Add ServerHomeTest and check the current view tree for a missing server heading and agent controls.
- [x] Use the landing project's Emocio wordmark, Inter and licensed vector marks. Define EmocioStyle, theme.xml and launcher artwork. Render the layered server motif with a native View.
- [x] Rework MainActivity, home resources and runtime controls. Keep one high-contrast action, real lifecycle state, expander rows for each agent and a tools section. Cover failure and progress states.
- [x] Align ProjectsActivity, TerminalActivity and Studio controls with the same palette.
- [x] Run offline builds, lint, Kotlin and JS tests, Android tests and visual checks in English and Georgian on the dedicated API 36 emulator. Verify user data is preserved. Keep all changes local.

## Verification notes

The public landing page returned HTTP 522. The checked-out landing page supplied the wordmark, palette, typography, agent marks and server artwork reference. The Android package identity and disk layout remain unchanged.

- Debug, installerLab and unsigned Release were built locally. Release used a placeholder HTTPS origin. All three lint reports had zero errors and three warnings about locale delivery and storage estimates.
- 146 JVM tests, 111 JavaScript tests (serialized after a timeout) and six Python verifier tests passed.
- The 341 MiB debug install ran into Android's free space reserve. For connected tests only, a local Gradle init script in build/emocio-ui.init.gradle selected the installerLab asset set and loopback feed for dev.emocio.uitest. The final Debug artifact was rebuilt with its full assets. The connected suite passed 23 tests. Hosted identity, sleeping tunnel and deliberate VM recovery were opt-in and skipped.
- On the separate installed lab APK, ServerHomeTest, InstallerUiTest, AgentRemoteAndroidTest and the offline InstallerBootTest passed. Boot reopened the existing test disk, verified its marker and stopped the VM. No personal account, remote job or live GitHub connection was used. The primary-package check-sample script was not run. RecoveryTest verified the sample using an isolated temporary directory.
- English and Georgian home screenshots were checked at 1080 × 2340. The Studio menu keeps all commands behind preview and explicit approval.
