# Encrypted relay · Emocio_API_36

For public HTTPS see the separate [hosted pilot](hosted-relay.md).

This is a single-device emulator lab on macOS. The relay and the trusted browser site listen on host loopback only. Neither is an internet deployment. Use this mode only with test data. The older **Remote HTTPS** option has a different trust model and can read the terminal.

## Pair

1. With the matching lab APK and both processes running, start the Linux terminal on the emulator. Open [the isolated Chrome launcher](../tools/sealed-browser.command) on the Mac.
2. Tap **Encrypted relay** or **დაშიფრული კავშირი**. Android shows a public device address and a private QR image for up to two minutes. Scan it using an offline reader you trust. A reader on another device must transfer the scanned link privately to the Mac. Its own loopback address cannot reach the lab.
3. Open the scanned link in that Chrome window, or paste it into the masked field at `https://127.0.0.1:19444/`. The link contains a secret. Do not upload it, save it to a file, share it, or use an online QR decoder. Keep clipboard synchronization and browser extensions in mind.
4. Wait for **Connected** and check the prompt before typing. Run `tty` or `claude --version`. Turning off the emulator screen leaves the Linux foreground service running.
5. Bookmark the address **without** the fragment. It stays the same through VM shutdowns, process restarts and preserving APK updates. The device ID is stored in app-private no-backup storage. Clearing app data or uninstalling removes the ID. The public address alone grants no access.
6. Reload or reconnect in the same tab within 15 minutes. A lost tab may hold the connection for 90 seconds. By default a new tab needs a new QR. A fresh session requires a QR unless you approved that browser in **Trusted devices**. Use **Stop remote access** or disable web access on Android. Verify the stopped state on Android. Stop Linux separately when finished.

## Trusted devices

This is opt-in for up to five private browser profiles in the local emulator lab. Trust alone grants no automatic startup.

1. With both local services running, use `tools/sealed-browser.command --trusted-profile` on the Mac. Follow the QR steps above and bookmark the address after the fragment disappears.
2. Choose **Trust device** on the connected page. On Android open **Trusted devices** (სანდო მოწყობილობები) and refresh if needed. Compare all 12 hexadecimal characters, then approve within two minutes. Anyone with the profile can operate the shell and use its signed-in accounts when remote access is enabled. Cancel if the codes differ.
3. Wait for the browser to confirm. If interrupted, check Android for the displayed code and revoke any unused entry before pairing again.
4. After a Linux restart, start **Linux terminal**, enable **Encrypted relay**, and open the bookmark in the same profile. Select **Reconnect** within two minutes. A different profile needs its own QR and approval. Only one profile at a time can attach. Old Linux jobs and scrollback do not survive a VM restart.
5. To revoke access even with Linux stopped or the browser offline, choose **Trusted devices → Revoke** for the matching code and confirm. Any current encrypted connection ends, including an offer or session with another profile. Re-enable the relay for remaining devices. A previously trusted profile may still display a local record but cannot use it to enter a new session.
6. **Stop remote access** ends this session and keeps the approval. **Forget device** removes the local profile's saved credentials. Always revoke from Android to invalidate the approval, especially after losing a device. Revoking the browser does not sign out of accounts or cancel shell jobs.

## Always-on

1. Use the local `-PremoteLab` APK and keep both Mac lab services running. Approve a profile as described above. Disable Web Terminal to end the manual connection. Leave the terminal ready or stop Linux.
2. Select **Always-on · Off** and confirm **Enable Always-on** on Android. This starts the terminal if necessary. After Android reboots the foreground service waits for the first unlock and checks that trust still exists. No new QR is issued. The bookmark in the approved profile offers **Reconnect**. Anyone with this profile can run shell commands while the screen is off.
3. After a network loss, input is disabled. Android retains the running VM, waits for the default network and backs off failed connections up to 30 seconds. An active trusted tab tries to reconnect for up to 15 minutes. The browser never resends terminal input. Inspect the result of any interrupted command before trying it again.
4. Disabling Always-on or Web Terminal, confirming **Stop remote access**, stopping Linux or revoking any browser disables future automatic starts. If the browser cannot confirm Stop, disable access directly in Android. Stopping remote access leaves the local shell running. Enroll new browsers via manual QR pairing only.

Automatic sessions use a fresh trusted-only offer. A claim without a first stream expires after one minute. Each offer lasts at most eight hours. Android sends a pulse every 12 seconds and the relay retires a silent device after 50 seconds. A disconnected browser can hold its slot for 15 minutes. After the window, open the bookmark and reconnect. Browser Stop blocks new input while waiting for the device to close the offer.

Android reboot starts a fresh shell. It cannot resume a running job. The lab omits direct boot, force-stop recovery and guarantees under battery restrictions. The matching local relay certificate is still required. This mode does not connect to the public relay.

### Emulator verification

Two clean boot checks on Emocio_API_36 started the foreground service without opening the activity. In an isolated package, pair a disposable profile and enable Always-on, then reboot Android after a clean guest shutdown that retains the setting. Check that the boot ID changed and the VM reached readiness. Verify a second profile cannot attach. In the approved tab set a shell variable to the current PID and append one line to a temporary counter file. Sleep the display, disable Wi-Fi and mobile data, verify the default network is absent and input is disabled, then restore both radios. Check automatic reconnection, the original VM and shell PIDs, and exactly one counter line. Both runs passed. After browser Stop and a clean local shutdown, a third boot started no service or VM. These checks used loopback and a temporary test profile. They do not measure physical-device power use or job recovery after a crash.

## Return after quitting Chrome

The default launcher uses temporary incognito storage. For a private Mac with the lab running, start `tools/sealed-browser.command --trusted-profile`, pair once, and select **Remember browser** after **Connected**. Save the address after the fragment disappears. Quit Chrome and reopen the same profile with that bookmark or run `tools/sealed-browser.command --trusted-profile /d/<device-id>`. Select **Reconnect**. This never repeats commands. A connection still in use can require waiting for the previous tab lease to expire.

Use the same origin, device address and profile. The trusted launcher isolates its profile under ignored `build/remote-lab/trusted-chrome-profile`. Keep the directory private. The relay permits reconnection for up to 15 minutes after disconnection within the eight-hour maximum. An abrupt browser exit may shorten the local window by one heartbeat. With only **Remember browser**, Android Stop, ending the VM, expiry, changing profiles or clearing browser data requires fresh pairing. **Forget browser** removes persistent access but leaves the current live tab active. **Stop remote access** ends that session. An offline browser cannot immediately remove data on a remote revocation. The server refuses it and the client clears the stale record on reconnect.

The short-lived option stores a wrapped session credential in IndexedDB with a non-extractable Web Crypto key and a tab reference. This protects against accidental plaintext storage. Anyone controlling that profile or running code on the trusted origin could use the login while valid. Do not remember a shared browser. The hosted site needs its own separately approved update.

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
* Trust enrollment uses a separate encrypted control message from a QR-authenticated peer. Android binds consent to that exact pending request and acknowledges it outside terminal replay. The browser stores a non-extractable Web Crypto HMAC key in IndexedDB. Android imports its copy into Android Keystore. Terminal clients never receive a management command through the PTY.
* An extended lab offer contains the QR proof, a fresh 32-byte nonce and up to five ticket digests. Each profile derives separate session tickets and encryption keys via HMAC-SHA256 over the device ID, nonce and purpose. The first claim consumes all choices. Android pins the proven slot before releasing replay. A relay sees the number of available slots and which one was used. The hosted protocol does not accept extended offers.
* Each attachment supplies 16 fresh browser bytes and a 32-byte Android challenge. Both sides derive separate input and output AES-256-GCM keys with HKDF-SHA256, bound to the public ID and direction. Each direction enforces successive 96-bit IVs with a bounded 32-bit counter. The browser proves possession before receiving replay and Android authenticates readiness before input is enabled. The relay forwards opaque packets and retains no scrollback. Android stores recent output in memory and can re-encrypt up to 128 KiB on reconnect. Failed input is never automatically replayed.
* The relay sees routing credentials, the public ID, sizes, timing and connection events. It can interrupt or delay traffic. A copied QR can race the intended browser. Compromise of the QR secret can expose recorded traffic for that session. There is no forward secrecy, security audit, multi-user admission system or protection against a compromised client. The lab binds loopback and accepts one Android registration at a time. Do not expose it to a LAN or the public internet.
* Sessions last at most eight hours. The application checks deadlines independently. The trusted page erases its tab credential on confirmed stream end, Stop or failed authentication. Network loss may require disabling access on Android. A stop acknowledgement by the relay does not prove Android received the message.

## Checks

Run the build, isolated instrumentation and Python suites from [AGENTS.md](../AGENTS.md). The Node tests cover the fixed cross-platform encryption vectors, tamper and replay rejection, attachment ownership, deadlines, credential removal, trusted-page policy and QR URL validation.

The live lab checked two independent app processes. Test instrumentation decoded the actual displayed QR with ZXing and transferred it in memory over a separate test-only HTTPS connection to isolated Chrome. A physical camera was not tested. The same public ID survived restart. Used and previous QR tickets were refused. With Android asleep, Chrome ran Claude Code version, UTF-8, resize, interrupt, 11 shipping checks and a discount byte comparison. A running command finished across reload, three more reloads restored history, and a second run completed a 32-second wait. Both Stop paths cleared browser credentials. No model inference or internet access test was performed.

During this run the test relay checked 41 browser submissions and 108 Android uploads for known terminal text markers after TLS termination. None matched. The browser test also checked that its terminal key was absent from request URLs, headers and bodies. These checks exercise the implementation and do not constitute an independent security assessment.

For the Trusted Devices check, use an isolated emulator package, clean Linux disk and two disposable browser profiles. Pair one profile by QR, compare the displayed fingerprint in Android, approve and verify the browser acknowledgement. Exit Chrome and cleanly stop Linux. Start Linux and the encrypted relay again. A blank profile must prompt for pairing. The approved profile must reconnect at the fragment-free bookmark. Run `tty` and `uname -sm` with the display asleep. Revoke from Android, check that terminal input is disabled, start a new offer and verify the revoked profile cannot connect. Remove the test profiles after the run. The separate Android instrumentation suite covers offline removal and cancellation.
