# Remote transport implementation plan

**Goal** — A slow local reader must not stall other Claude or Codex streams. Verify the Android frame format and reduce Android socket writes while the test emulator remains asleep.

**Architecture** — Preserve the eight CONNECT slots and the existing destination and TLS policy. Bound queued guest data per client and drain in order on close. Serialize a complete Android frame into a reusable buffer inside the existing writer lock.

**Tools** — Python socket pairs, Kotlin, Android instrumentation and the local Gradle cache.

- [x] Reproduce stalled delivery in lab/linux/test_tunnel.py before changing lab/linux/tunnel.py. Test orderly close and overload, keeping the original timeout and rejecting invalid frames.
- [x] In CodexTunnel.kt measure the old DataOutputStream framing and verify a replacement emits identical bytes in one write. Cover headers, partial buffers and the maximum payload.
- [x] Run the Python suite, verifier, Gradle debug build, lint and unit tests. Use a headless socket test only on dev.emocio.uitest under Emocio_API_36. Compare last wake times and primary process IDs.
- [x] Record the timeline and limits in docs/runtime-performance.md. Do not infer the cause of a provider-side disconnect from local throughput. No real account requests, screen changes or production APK update.
