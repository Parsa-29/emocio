# Encrypted relay · Emocio_API_36

For public HTTPS see the separate [hosted pilot](hosted-relay.md).

This is a single-device emulator lab on macOS. The relay and the trusted browser site listen on host loopback only. Neither is an internet deployment. Use this mode only with test data. The older **Remote HTTPS** option has a different trust model and can read the terminal.

## Pair

1. With the matching lab APK and both processes running, start the Linux terminal on the emulator. Open [the isolated Chrome launcher](../tools/sealed-browser.command) on the Mac.
2. Tap **Encrypted relay** or **დაშიფრული კავშირი**. Android shows a public device address and a private QR image for up to two minutes. Scan it using an offline reader you trust. A reader on another device must transfer the scanned link privately to the Mac. Its own loopback address cannot reach the lab.
3. Open the scanned link in that Chrome window, or paste it into the masked field at `https://127.0.0.1:19444/`. The link contains a secret. Do not upload it, save it to a file, share it, or use an online QR decoder. Keep clipboard synchronization and browser extensions in mind.
4. Wait for **Connected** and check the prompt before typing. Run `tty` or `claude --version`. Turning off the emulator screen leaves the Linux foreground service running.
5. Bookmark the address **without** the fragment. It stays the same through VM shutdowns, process restarts and preserving APK updates. The device ID is stored in app-private no-backup storage. Clearing app data or uninstalling removes the ID. The public address alone grants no access.
6. Reload or reconnect in the same tab within 15 minutes. A lost tab may hold the connection for 90 seconds. By default a new tab needs a new QR. A fresh session always requires pairing. Use **Stop remote access** or disable web access on Android. Verify the stopped state on Android. Stop Linux separately when finished.

## Return after quitting Chrome

The default launcher uses temporary incognito storage. For a private Mac with the lab running, start `tools/sealed-browser.command --trusted-profile`, pair once, and select **Remember browser** after **Connected**. Save the address after the fragment disappears. Quit Chrome and reopen the same profile with that bookmark or run `tools/sealed-browser.command --trusted-profile /d/<device-id>`. Select **Reconnect**. This never repeats commands. A connection still in use can require waiting for the previous tab lease to expire.

Use the same origin, device address and profile. The trusted launcher isolates its profile under ignored `build/remote-lab/trusted-chrome-profile`. Keep the directory private. The relay permits reconnection for up to 15 minutes after disconnection within the eight-hour maximum. An abrupt browser exit may shorten the local window by one heartbeat. Android Stop, ending the VM, expiry, changing profiles or clearing browser data requires fresh pairing. **Forget browser** removes persistent access but leaves the current live tab active. **Stop remote access** ends that session. An offline browser cannot immediately remove data on a remote revocation. The server refuses it and the client clears the stale record on reconnect.

The profile stores only a wrapped session credential in IndexedDB with a non-extractable Web Crypto key and a tab reference. This protects against accidental plaintext storage. Anyone controlling that profile or running code on the trusted origin could use the login while valid. Do not remember a shared browser. The hosted site needs its own separately approved update.

## Recreate the lab

Use the repository root, a current Node.js, OpenSSL 3, the existing Android build environment, installed Google Chrome, and only the ARM64 Emocio_API_36 AVD. Run each service in a separate terminal. Keep both processes running.

```sh
node tools/sealed-lab.mjs relay
```

```sh
node tools/sealed-lab.mjs ui
```

Stop Linux in the app before a preserving install. Check the emulator name and skip installation if it differs. ADB is for deployment and observing the AVD. The PTY transport requires no ADB forwarding or emulator console redirect.

```sh
test "$(adb -s emulator-5580 emu avd name | head -1 | tr -d '\r')" = Emocio_API_36 &&
  ./gradlew -PremoteLab :app:assembleDebug :app:testDebugUnitTest :app:lintDebug &&
  adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
tools/sealed-browser.command --check
tools/sealed-browser.command
```

Each process creates a different ephemeral TLS key and one-day certificate. Restarting the relay requires rebuilding and reinstalling the matching lab APK. Restarting the UI requires a fresh browser launch. The APK trusts the test certificate only at 10.0.2.2 in the lab variant. The regular debug APK excludes lab trust and displays setup guidance. The browser launcher verifies both loopback certificates against the local public copies and opens a temporary incognito Chrome profile with only the two test SPKI exceptions. Use this profile exclusively for the lab. Close Chrome, stop each service with Ctrl+C and reinstall a regular debug build after the lab for normal use. No system trust settings are changed.

## Protocol and limits

* The independent trusted page on 19444 serves local xterm assets. Its content security policy allows network requests to the relay on 19443. The relay serves no scripts. Android connects outbound through the emulator host alias. Both services run on one Mac here, so a compromise of the host can affect both.
* The QR contains two independent 32-byte random values in its fragment. Android registers the SHA-256 digest of the one-time ticket. The browser exchanges the ticket for a tab bearer. The separate terminal key remains with the endpoints. The client removes the fragment before the claim. By default the tab stores its key and bearer in session storage for reload. Opting in replaces that value with a record reference. Treat browser sync, QR images, copied links, browser history and the tab as sensitive. The user must trust the browser code and Android app.
* Each attachment supplies 16 fresh browser bytes and a 32-byte Android challenge. Both sides derive separate input and output AES-256-GCM keys with HKDF-SHA256, bound to the public ID and direction. Each direction enforces successive 96-bit IVs with a bounded 32-bit counter. The browser proves possession before receiving replay and Android authenticates readiness before input is enabled. The relay forwards opaque packets and retains no scrollback. Android stores recent output in memory and can re-encrypt up to 128 KiB on reconnect. Failed input is never automatically replayed.
* The relay sees routing credentials, the public ID, sizes, timing and connection events. It can interrupt or delay traffic. A copied QR can race the intended browser. Compromise of the QR secret can expose recorded traffic for that session. There is no forward secrecy, security audit, multi-user admission system or protection against a compromised client. The lab binds loopback and accepts one Android registration at a time. Do not expose it to a LAN or the public internet.
* Sessions last at most eight hours. The application checks deadlines independently. The trusted page erases its tab credential on confirmed stream end, Stop or failed authentication. Network loss may require disabling access on Android. A stop acknowledgement by the relay does not prove Android received the message.

## Checks

Run the build, isolated instrumentation and Python suites from [AGENTS.md](../AGENTS.md). The Node tests cover the fixed cross-platform encryption vectors, tamper and replay rejection, attachment ownership, deadlines, credential removal, trusted-page policy and QR URL validation.

The live lab checked two independent app processes. Test instrumentation decoded the actual displayed QR with ZXing and transferred it in memory over a separate test-only HTTPS connection to isolated Chrome. A physical camera was not tested. The same public ID survived restart. Used and previous QR tickets were refused. With Android asleep, Chrome ran Claude Code version, UTF-8, resize, interrupt, 11 shipping checks and a discount byte comparison. A running command finished across reload, three more reloads restored history, and a second run completed a 32-second wait. Both Stop paths cleared browser credentials. No model inference or internet access test was performed.

During this run the test relay checked 41 browser submissions and 108 Android uploads for known terminal text markers after TLS termination. None matched. The browser test also checked that its terminal key was absent from request URLs, headers and bodies. These checks exercise the implementation and do not constitute an independent security assessment.
