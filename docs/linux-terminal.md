# Linux terminal on Emocio_API_36

The debug app has two mutually exclusive modes. **GitHub workspace · Docker & Codex** keeps the existing Codex, Docker and GitHub workflow. **Start Linux terminal** selects an interactive Alpine ARM64 guest. Stop one mode before starting the other. Saving pending proposals before Stop is essential. The terminal has its own Git installation and does not mount the Codex workspace, Docker socket or credentials.

Use **Back** in the terminal to return to **Server controls**, then **Back to home**. Linux continues running. Tap the storage and memory panel for the device report. Only **Stop** requests a shutdown from these controls.

In the emulator lab, [Always-on](sealed-relay.md#always-on) starts only the terminal after the first unlock following a reboot. A network interruption keeps the current shell. A reboot ends its processes. An unclean shutdown can require a fresh Claude login because the previous checkpoint must be clean. No task is submitted at startup.

## Studio accounts

[Agent Studio](studio.md) mounts only the bundled Codex executable into the terminal. It also makes Git and Python available. Both agents can edit the same project under /projects using distinct unprivileged users. Their homes under /run are temporary. Optional [Studio login settings](remote-workflows.md) restore selected OAuth records after a clean shutdown. The following Remember Claude login instructions refer to the original shell's Claude profile only. Project folders and installed packages are persistent. These accounts share a Unix group and are suitable for trusted projects only.

## First run

1. From the report tap **Start Linux terminal** or **გაუშვი Linux-ის ტერმინალი**. After the first boot tap **Open terminal**. Allow about 2.7 GiB free after APK installation for a clean setup. The new data image has a capacity of 1152 MiB.
2. In the shell try `uname -m`, `tty`, `stty size`, `df -h /` and `apk add --no-cache jq`. The initial interactive shell is BusyBox ash. Use `apk add bash` and `bash` to change it.
3. Run `setup-claude` to add Anthropic's stable Alpine repository, install Bash, Git, curl and Claude Code, and print the installed version. Run `claude` inside a trusted project. Use your own account in the official sign-in flow. Never paste credentials into chat. The default Claude configuration directory is on a temporary filesystem and disappears when this VM stops.
4. **Copy** displays selectable text, including wrapped links. **Paste** asks before submitting control characters. Use the lower keyboard row for arrows, Tab, Esc and Ctrl+C. Back leaves the session running. **Stop** ends shell jobs and unmounts the terminal disk. Use it after commands finish. An Android force-stop, storage exhaustion or emulator crash may lose unsynced writes.

## Remember Claude login

1. With Linux stopped, choose **Remember Claude login · Off** and confirm **Remember**. Start the Linux terminal and run `claude auth login`. Complete sign-in privately. Do not paste codes into chat.
2. Use **Stop** and wait for shutdown. Look for **Claude login saved · Manage**. Restart Linux and verify with `claude auth status --json 2>/dev/null | jq .loggedIn`. A saved record is not proof that the provider still accepts the account.
3. Use `claude auth logout` to sign out in the guest, then stop normally. To disable remembering, use **Manage** or **Remember Claude login · On**, then **Turn off and delete**. This deletes the local key and data. Account-level revocation is separate.
4. After an interrupted sync or an unreadable record, delete it from **Claude login error · Manage**, re-enable and sign in again. A force-stop or crash can require reauthentication.

The Linux configuration stays on tmpfs. Only the OAuth login from `$CLAUDE_CONFIG_DIR/.credentials.json` is eligible, via the private terminal-only virtio channel. No CLAUDE_CONFIG_DIR backups, shell output or login codes are copied. Android keeps the encrypted record in no-backup storage and its AES-GCM key in Android Keystore. A pending record cannot be restored before the guest's final sync. Android never sends the record over the Web Terminal. A root shell, trusted browser user, or program in the guest can still read an active login. Use only a trusted debug emulator. The Codex workspace is separate.

## Boundaries

The shell is root inside a dedicated VM. It can modify or delete all of its own files. Run only trusted commands and packages. Do not use the debug device for production secrets. The app stores the terminal image privately under no-backup storage. Clearing Android app data or uninstalling removes both volumes. The service survives ordinary Activity changes. Long unattended or suspended execution is not guaranteed.

The VM has no external NIC or incoming network port. The private HTTPS CONNECT relay is mode-specific. In terminal mode the allowed hosts are `dl-cdn.alpinelinux.org`, `downloads.claude.ai`, `api.anthropic.com`, `claude.ai`, `platform.claude.com`, `console.anthropic.com`, `github.com`, `api.github.com`, `registry.npmjs.org`, `pypi.org`, `files.pythonhosted.org`. Tools must honor the proxy and use port 443. Redirects to other hosts, SSH, arbitrary network services, and LAN access are unsupported. Both guest and Android enforce the list. Keep them in sync.

A second virtio port carries length-delimited terminal bytes and window-size changes. The boot channel handles only lifecycle messages. A local, origin-restricted WebView uses vendored xterm.js 6.0.0 and addon-fit 0.11.0. Their MIT notices are next to the shipped files. Terminal history in Android is bounded and in memory only.

## Build and verify

The first debug build caches the official [Alpine v3.22 ARM64 root filesystem](https://dl-cdn.alpinelinux.org/alpine/v3.22/releases/aarch64/) and [Anthropic signing key](https://downloads.claude.ai/keys/claude-code.rsa.pub) in `build/linux`. They are SHA-256 checked before packaging. Claude Code itself is installed in the guest by signed apk packages using the [vendor setup guide](https://code.claude.com/docs/en/setup). The system volume is disposable. The data volume is seeded only on first install.

Run the debug gates in AGENTS.md plus `node --test app/src/test/js/terminal.test.js`. On the dedicated emulator verify a real PTY, signed package install, version command, Back and return, shutdown, and persistence after restart. Account authorization and a model turn are separate from a CLI launch.

## Emulator results, 2026-12-26

The debug APK was installed with data preservation on Emocio_API_36. The old 128 MiB workspace retained its timestamp and size. The first terminal start reached AC READY after 12.765 s. The terminal showed aarch64, /dev/pts/0 and a size of 25 rows by 49 columns. The screen worked with Georgian text, the keyboard, shell, and Ctrl+C. Installed jq 1.8.2 via apk and Git 2.49.1, Bash and Claude Code 2.1.352 via setup-claude. The interactive CLI reached the login choices. The API hostname returned HTTP 404 to an unauthenticated HEAD request to its root, which only checks transport.

After Stop confirmed unmount, the app process was stopped and reopened. Boot took 6.255 s. The project folder and versions of all three tools persisted. Home and screen off ran from 10:23:36 to 10:23:55 UTC. The guest printed 10:23:43 during this interval after an eight-second sleep. Returning to the app showed the same working directory and the CLI version. This is a short background test only. No credentials, authenticated inference, external Git writes, physical hardware tests or overnight runs were involved.

The final checks passed with 52 JVM, 7 isolated Android, 114 Linux lab, 6 renderer and 6 verifier tests. Android lint reported no issues.
