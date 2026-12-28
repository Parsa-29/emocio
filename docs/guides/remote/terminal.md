# Web Terminal

The emulator preview offers browser access to an active Linux shell. A paired browser can type commands and see new terminal output. Use a trusted browser and a disposable project.

## Android loopback

1. Start Linux. At an empty prompt, choose **Enable Web Terminal**. The browser takes keyboard control.
2. Choose **Open in browser** on the same Android device or open `http://127.0.0.1:18787/` there.
3. Enter the ten digits displayed in Emocio. This code allows one pairing within two minutes and five attempts.
4. Run `tty` and `emocio where` to verify the shell and project.

Loopback refers to the device running the browser. Do not expose the plaintext port to a network. **Connect Mac via ADB** is a separate developer path.

## Remote access

A separately configured [relay lab](relay.md) uses a QR flow. For native agent controls, follow [Codex](../agents/codex.md) or [Claude Code](../agents/claude-code.md). Each method grants different access. Stop the server from Android after the test.
