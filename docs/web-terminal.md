# Web Terminal on Emocio_API_36

## Android server

1. Start **Linux terminal** in Emocio and finish any pending shell input. Tap **Enable Web Terminal** (ჩართე ვებტერმინალი). This reserves keyboard control for the web browser. The guest and the server remain in the foreground service while the app is in the background.
2. Tap **Open in browser** (გახსენი ბრაუზერში), or visit `http://127.0.0.1:18787/` in a browser on this Android device. Enter the ten digits shown in Emocio. Do not share that code. It is valid for two minutes, five guesses and one pairing. Check for any unfinished command before typing. Old native scrollback stays private.
3. Use `tty`, `stty size` or `claude`. Login and billing are separate from browser pairing. Stopping Linux clears the temporary Claude login. Avoid keeping secrets in terminal history.
4. If a connection drops, return to the **same tab** within two minutes and use **Reconnect** or reload. Output replay is limited to 128 KiB. Lost keystrokes are never retried. To switch browsers, disable and re-enable Web Terminal for a fresh code.
5. **Stop web access** in the browser or **Disable Web Terminal** in Emocio closes the server and invalidates the browser session. Linux keeps running. The native terminal is available again.

The debug APK includes the browser client and xterm assets. Android serves a single document and uses same-origin POSTs for pairing, streaming output, resizing, input and revocation. Pairing secrets live in process memory and the bearer is scoped to the browser tab. No desktop server, adb forward, or host command is required for on-device use. The previous Mac relay is a separate, mutually exclusive mode.

### AVD host test only

The emulator hides guest loopback from the Mac. For external-browser testing only, the guest also accepts the emulator gateway 10.0.2.2 on virtual Ethernet 10.0.2.15. There is no wildcard or Wi-Fi listener. Only HTTP host 127.0.0.1:18787 is accepted. With the AVD running, use the [Android emulator console](https://developer.android.com/studio/run/emulator-console) command `redir add tcp:18787:18787` once for that emulator launch. Verify the host listener is restricted to 127.0.0.1, then use the same URL in the Mac browser. Remove with `redir del tcp:18787`. This is a host-only virtual network test. Never forward this plaintext service to a LAN or internet. For cross-device testing use the separate [Remote HTTPS mode](remote-https.md).

### On-device verification

Run isolated UI tests while the display is awake and port 18787 is free. The test-only WebView permits HTTP to 127.0.0.1 via an isolated test network policy. The regular APK delegates browser launch to Android. It does not need that test exception.

To repeat the optional live check, keep only Emocio_API_36 attached. With a clean, idle guest shell and no pending command, enable Web Terminal in the primary app and leave the code visible. Remove any emulator host redirection. Run `./gradlew -PisolatedChecks -PliveBrowserCheck -Pandroid.testInstrumentationRunnerArguments.class=dev.emocio.LiveBrowserTest :app:connectedDebugAndroidTest`. The test browser pairs through Android loopback, sends only `tty` and `uname -m`, verifies a PTY and aarch64, then stops browser access. ADB launches the test and collects its result. It carries no terminal traffic.

On Emocio_API_36 the live check passed without a desktop listener or ADB forwarding. In a separate screen-off test Chrome on the host used the emulator router. The VM kept PID 17597, Linux returned /dev/pts/0, jq 1.8.2 and Claude Code 2.1.352. Eleven shipping tests and the discount fixture passed, as did Ctrl+C, Georgian input, resizing, a seven-second command across reload, eight more reloads and browser shutdown. The initial multi-file client had intermittently lost a script during reload. The final response carries the page and all assets together. No model request was made in this test. The emulator's standalone Chrome onboarding was left untouched.

## Legacy Mac relay

This debug feature shares the same interactive Linux PTY with one browser on the Mac running the emulator. The CLI, files and foreground service run on Android. The browser relay requires local Node.js (tested with 25), an authorized adb connection on emulator-5580, and a modern browser. There is no LAN or public endpoint.

### Connect

1. In Emocio, start **Linux terminal**. If already using the native terminal, finish or cancel any pending input before leaving it. Return to the main screen and tap **Connect Mac via ADB** (Mac-თან დაკავშირება ADB-ით). That reserves keyboard input for web until disabled. Switching to Home and turning off the emulator display are fine.
2. On this Mac double-click **tools/web-terminal.command** in Finder. Alternatively run `node tools/web-terminal.mjs` in the repository. Keep the local process running. With `--no-open` open the private HTML launcher printed by the process in your browser. Never share that file. A plain HTTP URL alone does not grant access.
3. When **Connected** appears, the shell may already be running something. Earlier output is deliberately hidden. On a fresh shell, try `tty`, `stty size`, `claude --version` and `claude`. Use the official Claude login flow. Everyone controlling this terminal can read output and act with your guest permissions. Treat the paired computer and browser profile as trusted.
4. Reload the tab to reconnect. The relay replays up to 128 KiB of output from this connection, including any login prompts. It never retries keystrokes. Check the last command before sending more input. For full-screen programs a resize can help redraw.
5. **Stop relay** or Ctrl+C in the Mac launcher closes browser access. Closing the last tab starts a two-minute timeout. Neither stops a running guest task. Tap **Disable Web Terminal** (გამორთე ვებტერმინალი) on Android to revoke the socket and restore the native terminal. Stopping Linux also revokes it and clears the temporary Claude login.

### Relay transport and checks

The Android app listens on a private filesystem Unix socket only while opted in. It checks the peer UID. The Mac uses `adb shell -T run-as dev.emocio toybox nc -U files/web.sock` for binary terminal frames. No adb port forwarding, host shell endpoint, extra packages or external browser scripts are required.

Node serves only allowlisted files at a random 127.0.0.1 port. Requests require the correct host, origin, random bearer and tab identifier. The private mode-0600 startup file under ignored build/web contains a session credential passed in a URL fragment. The browser clears the fragment and keeps the credential in tab session storage. The launcher deletes the file on normal exit. An abrupt kill can leave a stale file. A new relay uses a new credential.

Run the gates from AGENTS.md and `node --test tools/web-terminal.test.mjs tools/web/client.test.mjs app/src/test/js/terminal.test.js`. For a manual screen-off check, confirm `mWakefulness=Asleep` and the foreground service before and after using the browser. Verify the terminal dimensions after resizing, Ctrl+C during sleep, reload during a delayed command, interactive Claude navigation, and socket revocation from Android. A CLI launch alone does not establish a completed model turn.

### Legacy relay verification

Chrome 159 connected to /dev/pts/0 in the ARM64 guest. The Linux terminal changed from 131 × 27 to 103 × 23. Georgian input, Ctrl+C, the saved checkout-trial fixture and a six-second command spanning a tab reload worked. The same VM PID and Android foreground service were observed with the screen asleep at 11:06:39, 11:06:52 and 11:07:00 UTC. Claude Code 2.1.352 responded to navigation and showed the login method selector. No account-backed task was submitted. A separate session rejected a second tab. Disabling access on Android closed the relay without stopping the guest. This was a brief emulator check. Physical devices and extended standby remain untested.
