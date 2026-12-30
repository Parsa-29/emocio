# Local project handoff

Run these commands from the Emocio repository on a trusted Mac. Use Python 3.11 or later, local Git for the optional state test and an existing OpenSSL 3 with CMS AES-GCM support for the disposable vault check. The CLI reuses the repository's GitHub and harness checks. It never signs in, starts an agent, fetches dependencies or runs imported commands. Select only synthetic test data in the emulator lab.

## Move a workspace from a Mac

1. Pause editors and agents. In Finder, double-click **Move workspace.command** in this directory. Choose one reviewed project and a private location outside it. Use a stable parent directory that only you can write to.
2. Read the Terminal list, exclusions and SHA-256 values. Inspect the source text for private data or unsafe instructions. Type `yes` to create a new local copy or press Return to cancel. Keep the report open for comparison. This step does not connect to Android.
3. In a paired Catalog 6 browser, open **Dashboard → Move from Mac**. Select the entire new `Emocio-…` folder. Check the file list and compare the project SHA-256 with Terminal. Choose **Send files**. Compare the Linux **Ready** digest too. Run `emocio inbox` and then `emocio receive NAME` with a new project name.
4. If the browser offers **Continue with skills**, finish the project import first. Check `emocio where`. Select that button and review the destination paths and second SHA-256 before sending. Compare the Linux digest. Run `emocio portable harness` to see changes, missing tools and conflicts. Repeat with `--approve APPROVAL` only after reviewing the guest plan. Run `emocio discard --confirm` after verifying the import. The [transfer guide](../../docs/portable.md) covers recovery and conflict handling.
5. **Dashboard → Open files** opens the active project. **View activity** checks job history without starting a task. The dashboard flags low battery, low free space or high heat from the current Android report. Process labels alone cannot verify sign-in.

The guest has one inbox, so the project and optional assistant files require separate consent. A disconnect or a new selection clears the pending second step. Check the inbox before retrying. Use **Upload reviewed folder** with just the `project` or `assistant` subfolder to retry a single stage. Compare the corresponding digest. The local `workspace.json` receipt helps detect changed files. It cannot authenticate the source.

The copy is plaintext. It includes eligible working files, including untracked and ignored files. The [harness rules](../harness/README.md) select project instructions, supported skills and their direct references separately. MCP settings become disabled review records. Commands, launch arguments, configuration values and sign-ins are excluded. Check for secrets embedded in other text yourself. The launcher never searches your home profile for skills, enables an integration or runs project code. Imported instructions may influence future agent sessions.

For the same workflow without Finder, run `tools/migration/emocio workspace SOURCE NEW_FOLDER --review`. Omit `--review` for a JSON preview. Repeat with `--approve PREVIEW_DIGEST` from its `approval` field to create the reviewed copy. The preview binds both selections and the destination. Keep the original Mac project unchanged until review finishes.

## Mac project handoff

Run the local launcher in this checkout. No npm install is needed. For a synthetic rehearsal, create a disposable example project, review its working tree and stage a private folder.

```sh
lab=$(mktemp -d)
tools/migration/emocio demo init "$lab/shop"
tools/migration/emocio migrate "$lab/shop" "$lab/reviewed" --include .
# Read the list and compare it with the source before substituting the approval digest.
tools/migration/emocio migrate "$lab/shop" "$lab/reviewed" --include . --approve PREVIEW_DIGEST
```

Repeat `--include` for selected files and subdirectories, for example `--include src --include package.json`. The first pass only previews eligible working files and their hashes. Inspect every path, especially ignored and untracked files. Exclusion counts and environment variable names summarize the whole source. A changed selection, byte, source or destination invalidates the approval. A successful second pass creates a separate plaintext folder and reports `staged: true`. It never connects to a server or installs project packages.

Pair the trusted local lab browser. Use **Upload reviewed folder** and check the SHA-256 against the CLI's `sha256` before sending. Check the same digest on the Linux **Ready** line, then run `emocio inbox` and `emocio receive shop`. The guest creates a fresh Git project. No history, credentials or package caches are copied. For large uploads use the manifest to review the full selection. The reverse snapshot flow is limited to 64 files and 256 KiB. To merge a subset of a larger upload, prepare a separate baseline containing only the approved return paths before changing the project.

## Inspect and select

```sh
lab=$(mktemp -d)
migration() { python3 -I -B tools/migration/cli.py "$@" ; }
migration demo init "$lab/demo"
migration scan "$lab"
migration plan "$lab/demo"
migration export "$lab/demo" "$lab/reviewed" --file sample.py --file check.py --plain
```

Scan looks for Git markers below the chosen directory. A fresh demo has none. It skips symbolic links, hidden folders, caches, local package installs and common build outputs. Plan gives eligible sizes, omission counts, possible binaries to rebuild, detected package managers and sign-in reminders. Only variable names from small regular `.env` files are shown. These are preliminary compatibility and credential checks. Review the actual files for embedded values and platform assumptions.

Only explicitly selected UTF-8 files move. Choose paths relative to the project, with ASCII letters, digits, underscores, dots and hyphens, beginning each component with a letter, digit or underscore. The maximum length is 180 characters. Hidden paths, links, browser profiles, common credential filenames and detected credentials are refused. All outputs require fresh names under existing trusted directories, outside the source for export. Keep source and destination folders private and stable during each operation.

Use the new plain directory for the encrypted lab browser upload. Upload limits are 2,048 UTF-8 files, 1 MiB each and 8 MiB total. Review and approve the destination separately. To prepare a reviewed AI configuration stage, use [the harness tool](../harness/README.md) first, then `migration export STAGE NEW_FOLDER --harness --plain`. This checks the staged manifest and its payloads again.

## Pinned local archive and resume

```sh
migration export "$lab/demo" "$lab/demo.zip" --file sample.py --file check.py
# Take the digest from the export report on the trusted source.
pin=$(shasum -a 256 "$lab/demo.zip" | cut -d ' ' -f 1)
migration verify "$lab/demo.zip" --sha256 "$pin"
migration transfer "$lab/demo.zip" "$lab/received.zip" --sha256 "$pin" --max-chunks 1
# Only repeat if the transfer reported complete=false.
# migration transfer "$lab/demo.zip" "$lab/received.zip" --sha256 "$pin"
migration import "$lab/received.zip" "$lab/checkout" --sha256 "$pin"
migration demo validate "$lab/checkout" --approve
```

The small demo fits one chunk. With a larger selection, `transfer` can pause after a chosen number of 64 KiB chunks. Start it again with the same paths and pin. The local receiver compares each cached chunk with the pinned archive, replaces damaged data, then publishes one new file. Keep the hidden partial cache private. This is a local filesystem recovery test. It does not measure browser traffic.

The ZIP is unencrypted. Keep the original digest on a trusted channel. Import refuses modified data, duplicate or conflicting names, unknown ZIP layouts and existing destinations. Limits are 256 paths, 1 MiB per file, 4 MiB total across all layers and 5 MiB for the ZIP. Import builds a private sibling directory and renames it after validation. No scripts run and no installed libraries, permission bits or operating-system metadata travel. Only `demo validate --approve` installs the two exact demo files into temporary storage, compiles the sample and runs the known test with isolated Python. A changed fixture fails review.

To rehearse a return, edit the isolated checkout, export the same paths to a second ZIP, verify the new digest and import into a new directory. Compare those files with the original before integrating changes. Never overwrite the source.

## Optional Git layers

Add `--git-state` to a local ZIP export after reviewing all selected versions, including deleted files. Use a normal local Git checkout with a real `.git` directory and a commit. Include each selected deleted or untracked path explicitly. The importer creates a new `handoff` branch with a synthetic baseline commit, rebuilds its index and writes working bytes, preserving staged and unstaged edits and deletions for ordinary mode-100644 files. It omits source history, refs, hooks, config, remotes, submodules and executable files. Inspect the result with `git status --short`, `git diff --cached` and `git diff`. Plain exports carry working bytes only.

## Synthetic checks

```sh
migration vault-demo
python3 -I -B tools/migration/test_cli.py -v
```

The vault demo creates temporary recipient material and a synthetic value, uses OpenSSL CMS authenticated encryption, verifies restoration and rejection of a modified envelope, then removes the temporary directory. It accepts no real credentials and never prints the value. This tests a temporary local cycle only. It supplies no phone key management, secure erasure or persistent secret storage.

The tests use generated projects and local directories. Guest installation, actual browser delivery, agent authentication and physical hardware need separate checks.

## Reviewed two-way sync in the loopback lab

Use only synthetic text files in a private, disposable profile. The return path sends a terminal control record through the existing encrypted PTY. The record can remain in terminal history and the downloaded JSON is **unencrypted**. Anyone controlling the shell could also emit a record. Never accept an unexpected download or treat its digest as proof of origin.

1. Keep the original `--plain` folder unchanged as the common baseline. The export report lists selected files, hashes, omission counts and the SHA-256 of the exact browser payload. Compare this last value in **Upload reviewed folder** and the terminal's **Ready** response. Check `emocio inbox` before `emocio receive demo`. This creates a new project. For a regular checkout, add `--compare-git` to `export --plain` to compare HEAD, index and working hashes for each selected file. Only working bytes travel. For already deleted paths use the local Git layers above.
2. After a disconnect, check the inbox first. If nothing is pending, select the same folder, check **Resume an interrupted upload** and send. The guest compares hashes for each 12,000-byte block. Above 4,500,000 encoded bytes it verifies four blocks together so the probe fits one frame. The browser sends the suffix starting at the first missing or damaged block. Stopping Linux discards the partial buffer.
3. Pause edits on both sides. In the paired loopback terminal select the same project. List **every** approved path relative to its root, including deleted files. Check each hash or missing marker before confirming.

```sh
emocio use demo
emocio snapshot sample.py check.py
emocio snapshot sample.py check.py --confirm
```

4. Compare both guest digests with the one displayed in the browser. Click **Save snapshot**. If interrupted, start again at step 3. Use the guest digest as PIN on the Mac. For the demo above, run the following from the Emocio repository.

```sh
migration sync "$lab/demo" "$lab/merged" --base "$lab/reviewed" \
  --snapshot "$HOME/Downloads/emocio-snapshot.json" --sha256 PIN
```

5. Compare `base_sha256` to the original export and inspect `hashes`, `from_mac`, `from_android`, `deleted` and `conflicts`. Repeat the command with `--approve APPROVAL` using the preview's `approval` value. Changed inputs invalidate the approval. Divergent edits and edit/delete conflicts block publication and leave both versions untouched. Resolve them manually before repeating. One-sided deletion omits the file from the merged copy. A missing selection, extra path or damaged snapshot is rejected.
6. The result is a fresh Mac directory of the selected files only. Review it before uploading it under a **new** Android project name. Use the verified merged folder as the next baseline and a separate working copy on the Mac. A fully deleted selection yields an empty directory and cannot be uploaded. Additions need a new explicit baseline. This workflow never overwrites the original tree, runs imported code, synchronizes Git history or watches files in the background.

## Beta.4 guest updates and restore

The optional `sync --device DIR` flag creates a second reviewed folder for applying selected changes to an existing guest project. The `restore` command verifies a downloaded snapshot before publishing files to a new folder. Follow the [guest transfer guide](../../docs/portable.md) for review steps, limits and recovery.
