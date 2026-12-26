# Remote HTTPS on Emocio_API_36

This page covers the original **Remote HTTPS** mode. For the separate, end-to-end encrypted emulator lab see [Encrypted relay](sealed-relay.md).

**Only use a dedicated gateway you control.** HTTPS protects each connection in transit. The gateway terminates both connections, serves the browser code and can see terminal data and execute commands as the Linux user. It has access to anything available in that shell, including authenticated tools. This prototype has no end-to-end encryption or independent security review. Keep the gateway private. Use an isolated browser profile and avoid typing secrets into a shared session.

## Connect

1. Start one trusted gateway in an interactive, private terminal. Use a dedicated HTTPS origin that both Android and the browser can reach. The TLS certificate must match the name and chain to a CA trusted by both. The command below binds to loopback by default. Supply a specific private interface IP as the last argument for a routed private network. Never forward the existing HTTP listener on 18787.
2. On Android, tap **Start Linux terminal**, then **Remote HTTPS**. Enter the exact lowercase HTTPS origin without a trailing slash and the 12-digit setup code shown by the operator. It expires after five minutes. Choose **Connect**.
3. Open the same origin in the other browser. Type the separate 10-digit PIN displayed on Android within two minutes. Each step allows five incorrect attempts. Both codes are single-use. The setup code stays out of the browser.
4. Once connected, check the current prompt. The terminal is the same Alpine PTY. Try `tty`, `claude --version`, then `claude` if the account is already configured. Browser access does not authorize a model account. You may turn off the Android screen.
5. Use **Stop remote access** in the browser or disable web access on Android. Linux stays running. Stop Linux separately to shut down the VM. After revocation or expiry restart the gateway and pair again.

```sh
node tools/remote-gateway.mjs https://relay.example.org:8443 /path/to/fullchain.pem /path/to/privkey.pem
```

The command is a template. Run with a current Node.js version, the checked-out source and bundled browser assets. Keep private keys outside the project. Avoid console recording, shared scrollback, proxies that buffer streams or record request bodies, and unrelated apps on this origin. This single-session process has no accounts, automatic restart, public DNS provisioning or managed hosting. For use away from home the operator must provide routing to a trusted gateway, for example via a private network. No computer or ADB bridge at the Android end is required. Internet-wide availability has not been tested.

## Session behavior

* Android opens outbound HTTPS. Remote access is opt-in and mutually exclusive with direct and ADB modes. The gateway checks the host, browser origin, bearer and active client ID. A successful POST acknowledges forwarding only. Inspect the prompt before retrying a command.
* One active stream is allowed. The browser keeps a bearer in tab session storage. Treat copied tabs and restored sessions as sensitive. The gateway buffers up to 128 KiB of recent output in memory after the first attachment. It never replays keyboard input.
* Reload or reconnect in the same tab within 15 minutes of detachment. A vanished tab can hold its lease for up to 90 seconds. Suspended browser tabs may need to reconnect. Sessions expire after eight hours. The Android connection must stay alive. Reopening the app or changing networks may require fresh pairing. A disconnected Android device immediately stops processing input on local disable. Server cleanup can be delayed by network failure.
* The Android foreground service supports screen-off operation on this AVD. Screen off alone does not demonstrate deep Doze, roaming or real handset reliability.

## Local TLS lab

Use the dedicated emulator only. Run `node tools/remote-lab.mjs` from the checkout with OpenSSL 3 available. The lab generates an ephemeral key in memory and writes only the public test certificate and the domain-scoped network policy under ignored `build/remote-lab/res`. Keep that process alive. In a second terminal build with `./gradlew -PremoteLab :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. After a clean VM shutdown install with a preserving update on Emocio_API_36. Open the setup dialog, then press Enter in the lab terminal.

The emulator uses `https://10.0.2.2:18443`. The host browser uses `https://127.0.0.1:18443` in a disposable test profile trusting only the lab certificate for this test. Use its SPKI fingerprint for the isolated Chromium session. Never disable certificate checks globally or install the CA on the device. There is no port forwarding. After testing, stop the lab and VM, rebuild without `-PremoteLab` and reinstall the regular debug APK. Do not distribute the lab APK.

Run `node --test tools/*.test.mjs tools/web/client.test.mjs app/src/test/js/terminal.test.js` for protocol, browser and parser checks. See [development checks](../AGENTS.md) for the isolated Android UI and workspace checks.

## Verified scope

In the emulator lab Chrome paired with Android over the virtual host link. ADB drove Android UI actions and observed power state. Neither ADB port forwarding nor emulator port redirection carried the terminal traffic.

With the screen asleep, Chrome reached the ARM64 PTY, ran Claude Code 2.1.352 version and help commands, resized the terminal, sent Georgian text and interrupted a process. The saved checkout passed 11 shipping checks and a byte comparison of the discount results. A running command completed across a page reload and eight further refreshes recovered history. A second session stayed asleep across a 66-second command and two browser heartbeats. Both browser Stop and Android disable left the same Linux process alive. Android disable cleared the browser credential.

No account-backed model request, public network, physical device or long-duration battery test was part of this exercise.
