# Local project handoff

Run these commands from the Emocio repository on a trusted Mac. Use Python 3.11 or later, local Git for the optional state test and an existing OpenSSL 3 with CMS AES-GCM support for the disposable vault check. The CLI reuses the repository's GitHub and harness checks. It never signs in, starts an agent, fetches dependencies or runs imported commands. Select only synthetic test data in the emulator lab.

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

Use the new plain directory for the encrypted lab browser upload. The browser limit is 64 files and 256 KiB of file data. Review and approve the destination separately. To prepare a reviewed AI configuration stage, use [the harness tool](../harness/README.md) first, then `migration export STAGE NEW_FOLDER --harness --plain`. This checks the staged manifest and its payloads again.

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
