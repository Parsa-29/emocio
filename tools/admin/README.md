# Invitation management for the Emocio beta

Use **Invite new device** to create a code before the device key is known. A code is valid for ten minutes. The first successful registration binds it to that installation. Select an inactive device directly to restore that specific installation. The registry has room for 32 identities including two reserved pilots and all revoked installations. Up to 16 invitations may be pending at once. Unbound invitations reserve space until redeemed, canceled or expired.

## Access

On the operator Mac open `~/Library/Application Support/Emocio/Admin/Emocio Admin.command`. The launcher signs a single-use login with the operator Keychain item and opens [the panel](https://relay.emocio.dev/admin). Open the launcher again if the 60-second login window or 15-minute session expires. Do not share the signed link, copy it into logs or sync the operator key. Opening the bare URL requires an existing session.

Create an invitation for an inactive installation. The code is shown once and expires in ten minutes. Close the dialog after transfer and cancel unused invitations. A retry from the original key can recover a lost registration response. Revocation disconnects the relay and blocks new downloads, including range requests. It does not wipe installed files, stop local Linux or interrupt a download already authorized. Revoking the original pilot can require a new enrollment-capable build to restore access.

## Deployment assumptions

- Run a single relay replica. Keep its named volume at `/srv/registrations` writable only by the service user. Preserve `registry.sqlite` across replacements. Production requires an existing registry. The first upgrade verifies a private snapshot named `registry.before-self-service.sqlite` against the live grants and logins before adding the identities table. Preserve a current protected backup separately. Restoring a stale snapshot can undo later revocations. If storage is lost, keep traffic closed until the registry is restored and checked.
- Preserve `/srv/data/v1` and mount the signed beta feed alongside it at `/srv/data/v2`. The service verifies both directories at startup and serves the second catalog. Preserve the protected POST route `/download-access` on the relay for signed reads. The installer checks the relay on every new challenge and signed read and fails closed if the registry is unavailable. Preserve HTTPS, host, authorization and device headers at the reverse proxy. Do not log cookies, request bodies or authorization headers.
- `RUNTIME_FEED=/absolute/path/to/v1 RUNTIME_FEED_V2=/absolute/path/to/v2 node tools/admin/package.mjs` verifies local inputs and generates two Dockerfiles under ignored `build/admin-check`. It needs the two provisioned public identity files, the catalog public pin and operator public key on the operator Mac. Keep the input identities in their original order. The packaging command does not deploy.
- Deploy the relay first, then the installer. Verify HTTPS responses and a signed transfer independently of container health. Confirm unauthenticated state returns 401 and catalog reads return 403. Never roll back to a static gate for a revoked key.

## Checks

Run `node --test tools/admin/*.test.mjs` and `python3 -B tools/admin/check_ui.py` locally. The browser fixture intercepts requests. Only with explicit authorization use the managed test runner on the designated emulator. Check denial before enrollment, enroll through a one-use loopback fixture, verify the signed catalog and relay before and after container replacement, then revoke only the secondary installation. Check both endpoints deny it and the primary exchange still passes. Do not put invitation codes in command arguments.
