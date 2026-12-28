# Relay and trusted devices

This workflow needs the isolated emulator lab built with `-PremoteLab` and the matching local relay and browser client. The standard terminal build does not provision a public relay.

## Pair a browser

Follow the [sealed relay lab setup](https://github.com/Parsa-29/emocio/blob/main/docs/sealed-relay.md) with a disposable browser profile. Start Linux, open the relay controls and pair using the private QR link. Verify the project with `emocio where` before typing a command.

The relay forwards encrypted traffic. The browser can still read the shell. Keep the pairing link, screenshots and browser profile private.

## Remember or revoke

Choose a trusted device only for a browser you control. Confirm enrollment on Android. After reconnecting, verify the selected project and check the last operation before retrying it. Remove the browser from Trusted Devices to revoke future access. Stop the active session when finished.

See [background operation](background.md) for recovery after reboot.
