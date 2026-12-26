# Web Terminal on Emocio_API_36

This debug feature shares the same interactive Linux PTY with one browser on the Mac running the emulator. The CLI, files and foreground service run on Android. The browser relay requires local Node.js (tested with 25), an authorized adb connection on emulator-5580, and a modern browser. There is no LAN or public endpoint.

## Connect

1. In Emocio, start **Linux terminal**. If already using the native terminal, finish or cancel any pending input before leaving it. Return to the main screen and tap **Enable Web Terminal** (ჩართე ვებტერმინალი). That reserves keyboard input for web until disabled. Switching to Home and turning off the emulator display are fine.
2. On this Mac double-click **tools/web-terminal.command** in Finder. Alternatively run `node tools/web-terminal.mjs` in the repository. Keep the local process running. With `--no-open` open the private HTML launcher printed by the process in your browser. Never share that file. A plain HTTP URL alone does not grant access.
3. When **Connected** appears, the shell may already be running something. Earlier output is deliberately hidden. On a fresh shell, try `tty`, `stty size`, `claude --version` and `claude`. Use the official Claude login flow. Everyone controlling this terminal can read output and act with your guest permissions. Treat the paired computer and browser profile as trusted.
4. Reload the tab to reconnect. The relay replays up to 128 KiB of output from this connection, including any login prompts. It never retries keystrokes. Check the last command before sending more input. For full-screen programs a resize can help redraw.
5. **Stop relay** or Ctrl+C in the Mac launcher closes browser access. Closing the last tab starts a two-minute timeout. Neither stops a running guest task. Tap **Disable Web Terminal** (გამორთე ვებტერმინალი) on Android to revoke the socket and restore the native terminal. Stopping Linux also revokes it and clears the temporary Claude login.

## Transport and checks

The Android app listens on a private filesystem Unix socket only while opted in. It checks the peer UID. The Mac uses `adb shell -T run-as dev.emocio toybox nc -U files/web.sock` for binary terminal frames. No adb port forwarding, host shell endpoint, extra packages or external browser scripts are required.

Node serves only allowlisted files at a random 127.0.0.1 port. Requests require the correct host, origin, random bearer and tab identifier. The private mode-0600 startup file under ignored build/web contains a session credential passed in a URL fragment. The browser clears the fragment and keeps the credential in tab session storage. The launcher deletes the file on normal exit. An abrupt kill can leave a stale file. A new relay uses a new credential.

Run the gates from AGENTS.md and `node --test tools/web-terminal.test.mjs tools/web/client.test.mjs app/src/test/js/terminal.test.js`. For a manual screen-off check, confirm `mWakefulness=Asleep` and the foreground service before and after using the browser. Verify the terminal dimensions after resizing, Ctrl+C during sleep, reload during a delayed command, interactive Claude navigation, and socket revocation from Android. A CLI launch alone does not establish a completed model turn.

## Local emulator verification

Chrome 159 connected to /dev/pts/0 in the ARM64 guest. The Linux terminal changed from 131 × 27 to 103 × 23. Georgian input, Ctrl+C, the saved checkout-trial fixture and a six-second command spanning a tab reload worked. The same VM PID and Android foreground service were observed with the screen asleep at 11:06:39, 11:06:52 and 11:07:00 UTC. Claude Code 2.1.352 responded to navigation and showed the login method selector. No account-backed task was submitted. A separate session rejected a second tab. Disabling access on Android closed the relay without stopping the guest. This was a brief emulator check. Physical devices and extended standby remain untested.
