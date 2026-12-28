# Codex

The bundled terminal includes Codex. Sign in from the Android terminal and complete verification on the official provider page.

```sh
emocio use starter
emocio login codex
emocio status codex
```

Use `emocio run codex` for an interactive local session. Exit it before pairing.

## Pair a Mac

1. In the Mac client, open **Settings → Connections → Control other devices → Set up** or **Add**.
2. In the active Android terminal, run `emocio pair codex`. Keep Android in view. The protected window shows a short-lived eight-character code for up to 90 seconds. It can contain letters and digits.
3. Enter it only in **Add a device**. It stays out of terminal history and Web Terminal.
4. In **This computer**, select the remote device before choosing `/projects/starter`. The project picker alone only lists projects for the selected device.

## Verify the destination

Send one sample request to create `codex-trial.txt` with a unique word. Verify with `cat /projects/starter/codex-trial.txt` in Android. Provider usage limits apply.

## Reconnect or stop

Use `emocio reconnect codex` for a previously paired client. If the device is missing, check the account and pair again. Use `emocio unpair codex` to stop the background server. Remove saved access separately in the provider client. Use `emocio logout codex` to sign out of the guest.
