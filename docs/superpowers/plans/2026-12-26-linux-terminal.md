# Linux terminal implementation plan

Use the existing debug VM, service and HTTPS relay on Emocio_API_36 only.
One session owns either the Codex workspace or an independent persistent Alpine volume.

- [x] Verify a new Alpine seed and test the separate networking policy in lab/linux and DestinationPolicy.kt.
- [x] Verify terminal-specific boot markers, disk preservation and framed PTY input/output before wiring LocalRuntime and the service.
- [x] Connect TerminalActivity and the localized runtime card. Keep secrets out of logs, URLs and Android saved state.
- [x] Exercise the Android build, lint, JVM, Python and isolated device tests.
- [x] Install preserving data. Verify shell commands, package installation, Claude startup, Home, Stop and disk persistence without sending prompts or handling credentials.
