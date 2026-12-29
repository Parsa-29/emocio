# Emocio self-service onboarding

The approved scope is a local registry and one new app on the designated AVD. No deployment, credential migration or account tasks.

- [x] Exercise unbound invites through tools/admin/managed.test.mjs before changing managed.mjs and installer.mjs. Bind exactly one public key on first redemption. Keep the static pilot default.
- [x] Exercise the optional invite button with tools/admin/check_ui.py and add it in index.html, client.js and style.css in both languages.
- [x] Test lab/linux/terminal.py with synthetic subprocesses first. Run only the packaged agent checks and approved installer on an explicit setup boot before interactive access.
- [x] In app/src/main/java/dev/emocio require ordered guest evidence in GuestEvents.kt and LocalRuntime.kt. Show progress, retry and login previews in MainActivity.kt and TerminalActivity.kt with localized resources. Isolate the build in app/build.gradle.
- [x] Use tools/runtime and InstallerBootTest.kt to exercise registration and resumed signed downloads, both CLI versions, clean stop and offline restart in dev.emocio.onboardinglab. Verify unit tests, lint, builds and the isolated UI suite. Preserve existing AVD installations.

## Emulator notes

- The trial uses a throwaway registry and a separate application ID. A registration receipt suppresses redundant prompts but never authorizes a download. The installer and relay check the same registered public key.
- A 300-second cutoff stopped two attempts during Claude installation under CPU emulation. Keep the package check bounded at ten minutes total across both attempts. Only setup boots receive extra startup time. Activating the verified disk independently of the agent marker lets retry skip the signed download. A timeout does not establish a package or network fault.
- Each sign-in preview uses its own activity monitor. The second dialog was visible on the device even when the shared test monitor had returned a stale activity. Never send a sign-in or model command as part of this check.
- The English and Georgian restarts on the same disk returned Claude Code 2.1.352 and codex-cli 0.180.0 via the PTY. The second run checked the saved probe. Both runs took place with the installer and relay forwarding removed. Other network connectivity was left enabled.

## Final verification

The fresh automated run passed all four instrumentation checks in one invocation. The forced transfer stopped and resumed at byte 4194304. The relay accepted the bound device. The slow run reached AC READY after 628 seconds, including 415 seconds in the Claude stage. The subsequent boot reached AC READY in 32 seconds. Times are single observations on the emulator.

Both Android builds and their 150 unit tests each passed. Lint reported three warnings per variant and zero errors. The separate UI suite had 24 passes and four opt-in skips, with the joint relay case run separately above. Node passed 122 checks and the Linux guest passed 198. No device login, model call or server deployment was tested.
