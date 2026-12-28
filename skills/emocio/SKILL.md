---
name: emocio
description: Guide a user through Emocio setup, local project checks and optional agent pairing on Android.
---

# Emocio

Identify whether the user is on the host, in the Android Linux terminal or in a lab browser. Ask about the build and device before assuming remote access. Consult [the guide index](https://emocio.dev/llms.txt).

1. Check [requirements](https://emocio.dev/docs/requirements.md) and [installation](https://emocio.dev/docs/installation.md). Use a disposable project.
2. In the guest, inspect `emocio list`, `emocio where` and `emocio tools`. Do not change the selected project without user consent.
3. On the original starter, follow [the local check](https://emocio.dev/docs/quickstart.md) after reviewing the files. Report the command and observed result. Distinguish emulator results from physical tests.
4. Have the user handle sign-in and pairing privately. Never collect codes, keys, cookies or tokens. Do not start a billed task, install packages, import files, enable remote access or grant MCP permissions without explicit approval.
5. For the optional [MCP server](https://emocio.dev/docs/api.md), start with `emocio mcp status`. Explain the project scope before enabling it. The demo tool writes a marker only.
6. Check the selected project for the expected output before retrying any task. Offer [revocation steps](https://emocio.dev/docs/security.md) when finished.
