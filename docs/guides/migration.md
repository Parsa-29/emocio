# Move a workspace

Use the local emulator lab and a disposable project. From a trusted Mac with Python 3.11 or later, run these commands in the [Emocio checkout](installation.md). Keep credentials, private configuration and personal files out of the transfer.

## Preview and stage

```sh
lab=$(mktemp -d)
tools/migration/emocio demo init "$lab/shop"
tools/migration/emocio migrate "$lab/shop" "$lab/reviewed" --include .
```

Read every selected path and hash. Inspect ignored and untracked files too. Replace `PREVIEW_DIGEST` with the digest from that preview only after review.

```sh
tools/migration/emocio migrate "$lab/shop" "$lab/reviewed" --include . --approve PREVIEW_DIGEST
```

## Receive in Linux

In the paired lab browser, choose **Upload reviewed folder** and select the staged directory. Match the CLI SHA-256 with both the browser and Linux **Ready** line. At the guest prompt, run `emocio inbox` and then `emocio receive shop` with an unused project name. Verify with `emocio where`.

## Return selected edits

Preview `emocio snapshot sample.py check.py` on a project with those files. Add `--confirm` only after reviewing the selection. Verify the digest before saving the JSON. The downloaded snapshot is plaintext. Use the [reviewed sync procedure](https://github.com/Parsa-29/emocio/blob/main/tools/migration/README.md) to merge into a new copy and review conflicts before uploading again. This is a manual exchange.
