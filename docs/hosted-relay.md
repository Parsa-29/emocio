# Hosted terminal for Emocio_API_36

**Example configuration only.** Hosted names in this checkout use reserved example.invalid hosts. They do not route to a live service. Replace both UI and relay names together in a private deployment. Keep all clients on the same protocol version.

The hosted debug build pairs one enrolled Android emulator with one browser tab. Keep it on test data. The [loopback lab](sealed-relay.md) is a separate deployment.

## Start a session

1. Start the Linux terminal on Emocio_API_36. Tap **Encrypted relay** (დაშიფრული კავშირი). Keep the VM running. Only start sharing when you are ready to pair.
2. Within two minutes, open the QR link in a trusted browser. Use a trusted offline scanner. If you already have the [terminal site](https://emocio.example.invalid/) open, paste the complete link into its masked field. Check the exact HTTPS origin before pasting. Never use online QR decoding, shared clipboards, screenshots or cloud link previews. Whoever claims the link first can control the guest shell.
3. Wait for **Connected**, verify the prompt and run `claude --version` or `claude`. Claude needs a valid account for model tasks. You can switch off the Android display. The emulator host must stay awake and connected.
4. Bookmark only the public address without the fragment. It identifies an installation and grants no access on its own. The same tab can reconnect within 15 minutes of disconnection. A missing tab can hold a lease for 90 seconds. A session lasts at most eight hours. Inspect the prompt before repeating interrupted input.
5. Choose **Stop remote access** and verify on Android. You can disable access on Android directly. Stop Linux separately.

## Enrollment and rollout

Build with `./gradlew -PhostedRelay :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`. Never combine hosted and lab flags. Use the project UI gate with `-PisolatedChecks -PhostedRelay` before touching the main install. Stop the guest gracefully and verify the correct AVD before a preserving update. Keep the debug signing identity. Run the app once to provision the device key.

The operator needs only two public values. ADB is used here for debug enrollment. Neither web traffic nor terminal traffic requires ADB forwarding.

```sh
set -e
test "$(adb -s emulator-5580 emu avd name | head -1 | tr -d '\r')" = Emocio_API_36
mkdir -p build/hosted
adb -s emulator-5580 exec-out run-as dev.emocio cat no_backup/relay-id > build/hosted/id
adb -s emulator-5580 exec-out run-as dev.emocio cat no_backup/relay-public.der > build/hosted/public.der
node tools/hosted-image.mjs relay build/hosted/id build/hosted/public.der > build/hosted/Relay.Dockerfile
node tools/hosted-image.mjs ui > build/hosted/UI.Dockerfile
```

Use the Dockerfile build type in the dedicated Coolify Emocio project. Keep the UI at `emocio.example.invalid` and the relay at `emocio-relay.example.invalid`. Both use a single instance on internal port 3000 with no published host ports, 192 MiB RAM and 0.5 CPU each. Use HTTPS, a trusted reverse proxy that overwrites forwarded headers, and no caching, script injection or response buffering. Keep origin TLS verification enabled. Confirm both `GET /healthz` responses and compare the served scripts with local files. Check a complete session because health checks do not exercise streaming.

The relay image admits only the enrolled ID and public P-256 key. A one-use challenge binds each opening to a signature made by AndroidKeyStore. Reinstallation or clearing app data requires re-enrollment. No private Android key, VM image, user account or pairing secret belongs in the build. Rebuilding the relay drops its in-memory sessions. For rollback stop sharing on Android, then restore the last reviewed image pair or stop only these two apps with operator approval.

## Trust boundaries

The [protocol and limits](sealed-relay.md#protocol-and-limits) also apply to hosted sessions. The two origins are separate containers on one server behind Cloudflare. The server, proxy and DNS operators can affect the JS delivered to the browser. A malicious page could read keystrokes and the pairing fragment. The relay carries encrypted terminal packets but sees routing data and timing. The browser and Android hold the terminal key. Session storage and QR contents are sensitive. This prototype has no independent security audit, fleet management, automatic failover or persistent login across browsers.

## Pilot verification

The hosted APK passed 106 JVM and 13 isolated Android tests. Lint reported one App Bundle language-split warning. All 66 Node and 120 Python tests passed. Both public health checks succeeded with normal TLS verification. The served terminal HTML, scripts and styles matched the build inputs when fetched with curl. In Chrome, CSP blocked an additional Cloudflare Insights script. Keep that restriction in place.

Two live sessions exercised the public origins with Chrome and Emocio_API_36 on the same Mac. Temporary instrumentation decoded the displayed QR and passed it in memory to the test browser through a separate loopback TLS fixture. No physical camera, separate carrier network or account-backed inference was tested. The fixture was removed. There were no ADB forwards or emulator redirects.

With Android asleep the browser ran Claude Code 2.1.352 version, UTF-8 text, interrupt, 11 shipping tests and an exact discount output check. Chrome reloaded four times without losing the command in progress or its result. A 32-second idle check completed in both sessions. Terminal resize matched the guest PTY. Used QR links were refused. Both browser and Android revocation cleared tab storage. The test observed no terminal key in browser requests. It did not inspect the proxy or prove absence of all disclosures.

A first live run encountered a busy stream after rapid reloads. The browser now sends an authenticated detach on page hide and retries a busy attachment for a bounded interval. A delayed detach cannot release a newer client. Never retry terminal input automatically.
