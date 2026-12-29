# Emocio pilot administration

Keep the existing isolated worktree and signed pilot identity. Manage only the two explicitly provisioned app keys on one AVD. No change to signing, DNS, browser origin, public distribution or GitHub.

- Test tools/admin registration, login, expiry, replay, restart and revocation against synthetic keys and a temporary registry.
- Verify UI and operator key flow locally. Restrict the relay to an explicit list of public keys. Check installer access with the current relay registry and fail closed.
- Verify both existing deployment configurations against rollback files. Mount private state on the relay only. Deploy the relay first, verify legacy access and then switch the installer.
- Use the isolated managed Android app to check invitation, signed catalog and relay, persistence across restart, and revocation. Verify original pairing and deny anonymous reads. Leave no pending test invites or active secondary access.
