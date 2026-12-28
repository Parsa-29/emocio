# Emocio server navigation implementation plan

**Goal** Make the server status useful and keep Linux running when returning home.

**Approach** Reuse the isolated installer worktree and native Android views. Keep runtime flags, browser gates, user disks, credentials and the package identity intact.

- [x] Reproduce the missing navigation and guide starting on the wrong step. Extend ServerHomeTest and InstallerBootTest.
- [x] In MainActivity replace StackArt with status and storage linked to diagnostics. Add a settings chooser with flags, a short guide action and localized steps. Keep the status visible after terminal exit. Add explicit controls and a route home without stopping Linux.
- [x] In TerminalActivity expose a labeled return control. Localize added labels and use vector icons.
- [x] Test both languages, guide, report, startup and return on the isolated API 36 emulator. Run build, lint, JVM, JavaScript and Python checks. No external accounts or deployment.

## Verification

Ran on the isolated API 36 emulator with the UI test package and installerLab. Checked English and Georgian settings, diagnostics, guide, terminal and return to home. Switching languages while starting Linux preserved the pending terminal launch. The offline boot test read the previous disk marker after returning home. Back during startup cancels only automatic navigation. Stop remains explicit.

Debug, release and installerLab builds passed. Each lint report had zero errors and three warnings about locale delivery and storage estimates. Passed 146 JVM, 111 JavaScript and 6 Python tests. Device suite had 23 passes and 3 opt-in skips (hosted relay, sleeping tunnel, crash recovery). The additional lab checks passed, including the offline boot.
