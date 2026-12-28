# Device requirements

Use **Check this device** on the home screen before starting Linux. Check available resources again after installing the app.

## Physical pilot

- Android 14, 15 or 16 with primary ABI `arm64-v8a`.
- A memory page size of 4 or 16 KiB. Passing the 16 KiB packaging check alone does not establish VM compatibility.
- At least 1.5 GiB of **available** RAM and roughly 2.7 GiB free storage for the terminal. Installed RAM is a different number.

If Android reports low memory, close other apps and repeat the check. Leave extra room for packages and projects. The physical pilot focuses on the local terminal.

## Emulator baseline

The debug reference is an Android 16 API 36 ARM64 emulator with 4 KiB pages, four cores, 4 GB RAM and 8 GB data storage. This is the environment for the [installation guide](installation.md). Screen-off testing here cannot predict battery life or uninterrupted operation on a phone.
