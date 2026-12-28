# Troubleshooting

Start with the symptom. Record your build type, Android version and exact step. Keep terminal history, codes and project content private.

## Linux will not start

Use **Check this device** and compare [requirements](requirements.md). Check available RAM and free space. Stop the other workspace before switching modes. For an interrupted installer download, resume it in the app. Avoid clearing app storage.

## The starter is missing

Run `emocio list` and `emocio where`. On an empty disk use `emocio prepare`. If you have existing projects, select one with `emocio use NAME` and use `cd` separately. Never overwrite a project to recreate the sample.

## Codex shows no device

Verify `emocio status codex`. Pair in the Android terminal, keep the protected window visible and select the remote device before the project. If already paired, try `emocio reconnect codex`. See [Codex](agents/codex.md).

## An MCP tool is missing

Check `emocio where` and `emocio mcp status`. Changing projects or restarting Linux invalidates access. Review [the grant](api.md) and restart the interactive agent. The demo tool needs an explicit demo grant.

## A background task went quiet

Check `emocio health`, reconnect to the client and inspect the project for results before retrying. A second submission can consume another provider request.
