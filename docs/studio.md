# Agent Studio · Usage and verification

The [original five-phase plan](superpowers/plans/2026-12-27-agent-studio.md) describes the goals. This report separates verified behavior from open questions. Tests used Emocio_API_36 on ARM64, a local HTTPS relay and a temporary Chrome profile.

See [pairing, sync and Docker](remote-workflows.md) for later changes. This report covers the initial Studio version (65f61ab).

## Your first project

Start the Linux terminal, open it and select **Studio**. Review the command and confirm it only when the shell is waiting at an empty prompt. The active project sets the agent's working directory. Use `cd` separately to change the terminal's working directory.

```sh
emocio new demo
cd /projects/demo
emocio tools
emocio plan
emocio status codex
```

Use `emocio login codex` or `emocio login claude` to sign in. Studio offers `setup-claude` if Claude is missing. Try `emocio run codex` for a local session or `emocio remote claude` for remote control. Substitute the other agent's name as needed. Press **Ctrl+C** to stop. To sign out, select the agent in Studio and choose **Sign out**. Stopping Linux clears both temporary profiles. Projects and installed packages stay on disk.

Both agents can edit projects in the shared group. Their sign-in directories are separate, but this offers insufficient protection against malicious code. Use only trusted projects. The original Claude Vault serves only the initial shell profile. Never copy authorization codes, profiles or cookies.

## Transfer a project from a Mac

Create a test export from the repository root. Review the files before sending them. The folder picker cannot reliably detect symlinks or every type of secret.

```sh
lab=$(mktemp -d)
python3 -I -B tools/migration/cli.py demo init "$lab/shop"
python3 -I -B tools/migration/cli.py plan "$lab/shop"
python3 -I -B tools/migration/cli.py export "$lab/shop" "$lab/reviewed" --plain --file sample.py --file check.py
```

After pairing through the [local encrypted terminal](sealed-relay.md), choose **Upload reviewed folder**, select only `reviewed` and check the list. Uploads allow up to 2,048 UTF-8 files, each up to 1 MiB, with an 8 MiB total limit. Transfers in the other direction allow 64 files and 256 KiB total. Wait for `Ready`. You must create the project explicitly. To cancel, run `emocio discard --confirm`. Incoming files expire when Linux stops.

```sh
emocio inbox
emocio receive shop
cd /projects/shop
python3 -I -B -m py_compile sample.py
python3 -B check.py
emocio commit sample.py baseline
emocio worktree verify
```

Use these commands only for the demo above. For other projects, review `emocio plan` first. For example, `emocio restore npm --confirm` requires a matching lockfile and an installed package manager. Package installation and configuration may execute code. Receiving a project alone installs nothing.

Prepare the [instruction bundle](../tools/harness/README.md) separately with `stage` and `export --harness --plain`. Transfer the folder the same way, then inspect the diff in the terminal. Review the instructions and each skill. Only if you approve the changes, replace APPROVAL with the value from the review.

```sh
emocio harness import /run/incoming /projects/shop --diff
emocio harness import /run/incoming /projects/shop --apply APPROVAL
emocio discard --confirm
```

## Verification results

| Plan items | What we verified | Limitations |
| --- | --- | --- |
| 01–02 | Codex 0.180.0 and Claude Code on ARM64 Linux, Remote Control options for both CLIs and the absence of a signed-in account in the isolated Codex profile | CLI availability alone leaves account connectivity unverified |
| 03–04 | Studio can launch both providers' commands | Host visibility in ChatGPT, control from Claude and real tasks require separate live tests |
| 05–08 | Two unprivileged users, a shared project, separate Git worktree, command preview, Ctrl+C and CLI status | Automatic recovery covers the Emocio relay. Studio does not manage provider connection state or recovery |
| 09–10 | Create, list and select projects, restore the selection after restart, receive local files and restrict HTTPS clone URLs | This test used neither a private account nor a live clone |
| 11–14 | Bundled Git and Python, tool and lockfile detection, static checks for Compose risks and an installation plan | Some toolchain versions remain untested. The terminal has no Docker socket. No Compose project ran |
| 15–17 | `emocio network only github.com`, `off` and `default`, storage, Git commit, branch, diff, revert and worktree | The active project's policy applies to all new terminal connections. Stop agents before switching projects. Restart Linux to close existing connections. Exact package sizes are unknown in advance |
| 18–22 | [Mac CLI](../tools/migration/README.md), QR pairing, browser transfer, SHA-256, temporary storage and separate confirmation for new projects | The browser accepts only reviewed plain exports. This workflow runs in the local lab |
| 23–24 | Selected Git state in a local ZIP, environment variable names and an encrypted vault test with synthetic data | The browser sends working files only. History, real secrets and browser sessions stay behind |
| 25–27 | Compilation and testing of a sample Python project on the emulator, local archive resumption and repeated chunks | Restoring with npm, pnpm, Bun or uv requires separate confirmation and available packages. Reselecting a folder in the browser resends chunks. The emulator compares them with chunks already received in the same VM |
| 28–30 | Receiving, comparing and approving AGENTS.md and SKILL.md with the screen off, MCP classification and disabled templates | Enabling MCP servers requires separate review |
| 31–35 | Simulated sign-in and revocation, instructions, disabled hooks, selected descriptions, conflicts and two-way comparison of two local folders | Files change one at a time. Review the diff after interruptions. Live OAuth and automatic phone-to-Mac sync remain unverified |
| 36–43 | [Diagnostic APK](phone-pilot.md), ABI and SDK limits, ELF checks, RAM, CPU, disk, startup timings and sensor readings | Physical phones, launches with 16 KiB pages and sustained load require separate tests |

## Repeat the tests

Run these commands in addition to the [standard project checks](../AGENTS.md).

```sh
python3 -B -m unittest discover -s lab/linux
python3 -B -m unittest discover -s tools/migration
python3 -B -m unittest discover -s tools/harness
python3 -B -m unittest discover -s tools -p test_check_apk.py
```

Run `StudioLiveTest` only on a clean `dev.emocio.uitest` installation on Emocio_API_36. Build with `-PisolatedChecks -PliveBrowserCheck` and pass `-e studio yes -e class dev.emocio.StudioLiveTest` to the runner. Installing Claude is optional. For a live browser test, use a disposable profile, a QR code and the demo above. Never save the pairing link or private terminal contents.
