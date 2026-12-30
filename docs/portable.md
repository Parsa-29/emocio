# Project transfers in beta.4

Use the paired browser on a disposable local enrollment and the Catalog 6 guest. Run host commands from this checkout using Python 3.11 or newer. Use only a reviewed test project. Pause agents and editors on both sides before comparing files. Confirm the guest project with `emocio where` each time.

Choose **Upload reviewed folder**, compare the exact file list and SHA-256 with your host report, then send. Compare the guest's **Ready** digest too. The temporary inbox accepts one folder at a time. Review it with `emocio inbox`. A Linux restart clears the inbox. After applying or cancelling a harness or sync, use `emocio discard --confirm` to clear it manually.

## Import skills and review MCP dependencies

On the host, replace `shop` with the path to the project. Use new paths for each stage. Review the [selection rules](../tools/harness/README.md) and inspect the source instructions and referenced files before transfer.

```sh
python3 -I -B tools/harness/migrate.py scan shop --with-references
python3 -I -B tools/harness/migrate.py stage shop harness-stage --with-references
tools/migration/emocio export harness-stage harness-upload --plain --harness
```

Upload `harness-upload`. In the guest, select the destination with `emocio use shop`. Run the first command, inspect the project, skill paths, dependencies, disabled integration records, proposed changes and conflicts. Only repeat with the reported `approval` hash if you trust the content.

```sh
emocio portable harness
emocio portable harness --approve APPROVAL
```

This validates the incoming files and the destination again, then checks the applied bytes and shared permissions. Existing edits and colliding skill names block the import. MCP servers and hooks remain disabled in `emocio-review`. Recreate trusted commands, endpoints and sign-ins separately. Environment variable names can be present in the review records. Configuration secrets, sessions, executable hooks and raw MCP launch arguments stay behind. Imported skills may affect later agent runs.

## Sync both sides of a reviewed selection

Use the [initial export](../tools/migration/README.md) as an unchanged `base`. For example, export `sample.py` and `check.py` from `shop` with `tools/migration/emocio export shop base --plain --file sample.py --file check.py`, upload `base`, then run `emocio receive shop` in the guest for an unused project name. Work separately on the Mac and in Emocio.

1. In the guest, use `emocio snapshot sample.py check.py` to review **every** original path. Include deleted paths so the result records them as missing. Repeat with `--confirm` to send.
2. Compare the guest and browser digests, then select **Save snapshot**. Preserve that JSON and its digest for recovery. On the host, replace `SNAPSHOT` with the downloaded path and `PIN` with its SHA-256.

```sh
tools/migration/emocio sync shop merged --base base --snapshot SNAPSHOT --sha256 PIN --device device-stage
```

3. Review changes in each direction, deletions and conflicts. If the two copies diverged on the same path, resolve that path manually and review again. Repeat with `--approve APPROVAL` only for a clean preview. The host publishes the selected files to a fresh `merged` directory and a separate `device-stage` for upload. Your original host checkout is preserved.
4. Upload `device-stage` and compare the `device_sha256` value. In the guest, run `emocio portable sync`. Check the selected project, previous and merged hashes and deletions. A change to **any** selected file since the snapshot blocks the update. Repeat with `--approve APPROVAL` using the guest's own hash. Explicitly add `--allow-delete` only for reviewed deletions.
5. Check both copies. Integrate the merged files into your working copy separately. Keep the unchanged merged selection as your next baseline. New paths require a fresh baseline.

Updates are applied one file at a time. Existing guest files keep their owner and group execute bits. Restored files start without execute permissions. Pause all writers first. After an interruption, compare both versions and the saved snapshot before retrying. A concurrent write or power loss may leave a hidden `.emocio-sync-*.previous` file beside the destination. The tool does not continuously monitor files or synchronize Git history.

## Back up and restore

Run `emocio portable backup` in the guest. Check every included path, the exclusion count and the project name. Repeat using `emocio portable backup --approve APPROVAL`. Compare the SHA-256 and save the snapshot as above. You can export a separate skill and integration stage with `emocio portable backup --harness`, then repeat that command with its own approval. This includes supported instructions, skills with direct references and disabled templates. Optional memory, subagents and other files need a separately reviewed harness export.

On the host, use a fresh output folder and the digest from your original review.

```sh
tools/migration/emocio restore SNAPSHOT recovered --sha256 PIN
```

Inspect and upload `recovered` to the destination device. Run `emocio receive shop-restored` with a fresh project name. For a separate harness backup, repeat the host restore into another folder and upload it to the selected project using the **Import skills** steps. Snapshot deletions, inconsistent hashes and existing restore destinations are rejected.

The return channel supports at most 64 UTF-8 files and 256 KiB total per snapshot, including any harness metadata. Automatic project backups omit hidden directories, linked files, common sensitive paths, log files, binary data and suspected secrets. They exclude Git history, installed packages, Keystore values, agent sessions and Android settings. Check exclusions manually. Pattern matching cannot identify every secret. Snapshot contents travel through terminal output and may remain in scrollback. Downloads are plaintext. Keep them private. A shell process can imitate a snapshot or a digest, so accept only transfers you requested in a trusted session.
