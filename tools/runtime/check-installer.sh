#!/bin/sh
# Local test only. Use a fresh installerLab package and a signed --interrupt-once feed.
set -eu
cd "$(dirname "$0")/../.."
serial=${ANDROID_SERIAL:-emulator-5580}
case "$serial" in emulator-[0-9]*) ;; *) exit 2 ;; esac
device() { adb -s "$serial" "$@"; }
avd=$(device emu avd name | tr -d '\r' | head -1)
case "$avd" in AgentCheck_API_36|Emocio_API_36) ;; *) exit 2 ;; esac
test "$(device shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(device shell getprop sys.boot_completed | tr -d '\r')" = 1
test -s build/runtime-feed/public.txt
if device reverse --list | grep -q 'tcp:18791'; then
    echo "Port 18791 is already forwarded. Leaving it untouched." >&2
    exit 2
fi
apk=app/build/outputs/apk
device install -r --streaming "$apk/installerLab/app-installerLab.apk"
device install -r --streaming "$apk/androidTest/installerLab/app-installerLab-androidTest.apk"
device shell input keyevent KEYCODE_WAKEUP
device shell wm dismiss-keyguard
runner=dev.emocio.installerlab.test/androidx.test.runner.AndroidJUnitRunner
exercise() {
    label=$1
    shift
    echo "Running $label"
    log=build/installer-"$label".log
    device shell am instrument -w "$@" "$runner" >"$log" 2>&1 || { tail -25 "$log"; return 1; }
    tail -18 "$log"
    grep -q 'OK (1 test)' "$log"
}
run_boot() {
    exercise "$1" -e installCase "$1" -e class dev.emocio.InstallerBootTest
}
remove_route() { device reverse --remove tcp:18791; }
connect() {
    device reverse tcp:18791 tcp:18791
    trap remove_route EXIT
}
exercise ui -e class dev.emocio.InstallerUiTest
connect
run_boot first
run_boot resume
remove_route
trap - EXIT
run_boot offline
connect
run_boot checks
