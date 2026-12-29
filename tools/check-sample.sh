#!/usr/bin/env bash
# Verify only the shipped exercise. No personal project is read or run.
set -euo pipefail
cd "$(dirname "$0")/.."
serial=${1:?Usage: tools/check-sample.sh emulator-5580}
if [[ "$serial" != emulator-* || $(adb -s "$serial" shell getprop ro.kernel.qemu) != 1 ]]; then
    echo "Select the Emocio emulator explicitly." >&2
    exit 2
fi
package=${2:-dev.emocio}
case "$package" in dev.emocio|dev.emocio.uitest) ;; *) exit 2 ;; esac
mkdir -p build/lab
candidate=build/lab/shipping.py
adb -s "$serial" exec-out run-as "$package" cat files/sample/shipping.py > "$candidate"
python3 -I -B lab/control/verify.py "$candidate"
git diff --no-index -- lab/checkout/shipping.py "$candidate" || test "$?" -eq 1
