# Relay and trusted devices

With beta.3, a registered device can remember browsers you approve on Android. Open [Emocio Web Terminal](https://app.emocio.dev/) in a private browser profile you control. The [local test setup](https://github.com/Parsa-29/emocio/blob/main/docs/beta3-local.md) uses separate credentials.

## Pair a browser

Start Linux and select **Encrypted relay** in Emocio. Scan the QR code and open the link in your chosen browser. You can also paste the scanned link into the pairing form. Verify the project with `emocio where` before typing a command.

The relay forwards encrypted traffic. The browser can still read the shell. Keep the pairing link, screenshots and browser profile private.

## Remember or revoke

**Remember browser** returns to the current session for up to 15 minutes. For access across Linux restarts choose **Trust device**, compare the code on Android and in the browser, then approve it in **Trusted devices**. Bookmark the address after the private fragment disappears. After reconnecting, verify the selected project and check the last operation before retrying it. Remove the browser from Trusted Devices to revoke future access. Stop the active session when finished.

## Check the server

Open **Dashboard** for uptime, CPU activity, observed agent processes, memory, free space and battery readings. Missing readings are marked unavailable. Check the timestamp before acting on a report. The dashboard does not send commands to your terminal.

See [background operation](background.md) for recovery after reboot.
