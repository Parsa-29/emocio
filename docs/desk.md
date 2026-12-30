# Work on the active project from a paired browser

Start Linux, select a project with `emocio use NAME` and connect from a browser you control. Refresh the file list after switching projects. These actions are available on a compatible workspace runtime. A terminal-only connection cannot use them.

## Files

Review the project and path before saving. The desk handles UTF-8 text up to 256 KiB per file. It skips hidden paths, links, private filenames, generated directories and unsupported formats. A file may appear in the list and still be refused on open if its contents resemble a secret. Detection is best effort. Keep credentials out of ordinary project files.

Unsaved browser edits are lost on disconnect. Saving uses the SHA-256 of the last version you read. If the file has changed, reopen it and merge your edits. A new file requires an unused path. Keep other writers paused during the final save. The project lock coordinates desk requests only. For a transfer in progress the guest keeps one private partial file per project in temporary storage. Starting another transfer replaces this slot. A Linux restart discards it.

## Git

Inspect status and the diff for one file. Commit that file with a message, or create and switch to a new branch. Reopen a file if it has changed since review. The desk commits exactly the reviewed bytes, without Git clean filters. Staged edits to that path block the commit. Other staged files stay staged and are excluded from the commit. The branch action needs an existing commit. Projects with a redirected Git directory, custom filters or unsupported configuration require manual review in the terminal.

Push is opt-in. Use only a trusted project and a dedicated token restricted to that repository with permission to write contents. In Studio load the following project variables.

- Set `EMOCIO_PUSH_ORIGIN` to the exact existing HTTPS GitHub origin, including the repository path and any `.git` suffix.
- Set `EMOCIO_PUSH_TOKEN` to the write token. Keep this value out of project files and the terminal.

Review the existing origin, current branch and exact commit before confirming. Review the entire history being published, including earlier commits. Missing credentials or a changed destination block the push. The desk cannot force an update, add a remote or prompt for authentication. The read-only GitHub workspace token is never reused.

The guest reads the selected project's private temporary file and supplies a URL-specific HTTP header in the push process environment. No credential is added to command arguments or saved to a Git config file. Processes running as the same user or as root may be able to inspect process environments. Pause untrusted jobs and unload credentials after use. Check the result before retrying after a timeout.

## Agents and background jobs

The offline check verifies Git object connectivity. It does not run project code. For Claude Code or Codex, sign in and complete any native pairing separately before starting the supervisor. Starting a supervisor requests remote control for a trusted project. It never sends a prompt. Confirm connectivity in your provider client. Native clients may still require an interactive terminal.

Jobs run independently of the browser while Linux remains active. Reopen the same project to see the latest 32 jobs, including start time, state and exit code. Credential output, terminal text and model responses are excluded from this history. Stop requests target only a job started by the desk. Refresh to see whether it finished or stopped. Switching projects does not cancel running jobs. A guest shutdown can leave an interrupted entry. No automatic replay occurs on reconnect or reboot.

## Local verification

Run `python3 -B -m unittest discover -s lab/linux -p test_desk.py -v` from the checkout. The tests use disposable projects, a simulated supervisor and a stub at the network boundary. They do not verify provider sign-in or a live push.
