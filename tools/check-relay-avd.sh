#!/bin/sh
# Requires :app:assembleDebug :app:assembleDebugAndroidTest -PisolatedChecks -PhostedRelay
set -eu
cd "$(dirname "$0")/.."
serial=${ANDROID_SERIAL:-emulator-5580}
case "$serial" in emulator-[0-9]*) ;; *) exit 2 ;; esac
device() { adb -s "$serial" "$@"; }
case "$(device emu avd name | tr -d '\r' | head -1)" in AgentCheck_API_36|Emocio_API_36) ;; *) exit 2 ;; esac
test "$(device shell getprop ro.kernel.qemu | tr -d '\r')" = 1
if device reverse --list | grep -q 'tcp:19446'; then exit 2; fi
apk=app/build/outputs/apk
aapt="${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/36.0.0/aapt"
"$aapt" dump badging "$apk/debug/app-debug.apk" | grep -q "^package: name='dev.emocio.uitest' "
"$aapt" dump badging "$apk/androidTest/debug/app-debug-androidTest.apk" | grep -q "^package: name='dev.emocio.uitest.test' "
"$aapt" dump resources "$apk/debug/app-debug.apk" | grep -q 'dev.emocio.uitest:bool/hosted_relay: t=0x12 d=0xffffffff'
device install -r --streaming "$apk/debug/app-debug.apk"
device install -r --streaming "$apk/androidTest/debug/app-debug-androidTest.apk"
node tools/relay-avd.mjs &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
curl -fsS --retry 10 --retry-connrefused --retry-delay 1 http://127.0.0.1:19446/healthz -o /dev/null
kill -0 "$pid"
device reverse tcp:19446 tcp:19446
trap 'device reverse --remove tcp:19446; kill "$pid" 2>/dev/null || true' EXIT
device shell input keyevent KEYCODE_WAKEUP
device shell wm dismiss-keyguard
device shell am instrument -w -e relayCheck 1 -e class dev.emocio.EnrollmentAndroidTest,dev.emocio.HostedRelayAndroidTest dev.emocio.uitest.test/androidx.test.runner.AndroidJUnitRunner >build/relay-avd.log
tail -22 build/relay-avd.log
grep -q 'OK (3 tests)' build/relay-avd.log
