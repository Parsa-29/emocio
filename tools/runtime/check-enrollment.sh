#!/bin/bash
# Use only after assembling the separate -PenrollmentLab instrumentation build.
set -euo pipefail
umask 077
cd "$(dirname "$0")/../.."
serial="${ANDROID_SERIAL:-emulator-5580}"
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
device() { adb -s "$serial" "$@"; }
case "$(device emu avd name | tr -d '\r' | head -1)" in AgentCheck_API_36|Emocio_API_36) ;; *) exit 2 ;; esac
test "$(device shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(device shell getprop sys.boot_completed | tr -d '\r')" = 1
pkg=dev.emocio.enrollmentlab
server=(node tools/runtime/enrollment-avd.mjs)
checks=build/recovery-check
if [[ ${1:-} == --self-service || ${1:-} == --panel ]]; then
  [[ "$serial" == emulator-5580 ]]
  pkg=dev.emocio.onboardinglab
  server=(node tools/runtime/onboarding-avd.mjs --interrupt-once)
  checks=build/onboarding-check
elif [[ $# != 0 ]]; then
  exit 2
fi
packages=$(device shell pm list packages "$pkg")
if grep -F "package:$pkg" <<<"$packages"; then
  echo "Fresh enrollment needs an empty $pkg target. Existing data preserved." >&2
  exit 2
fi
mappings=$(device reverse --list)
if grep -Eq 'tcp:(19446|18791)' <<<"$mappings"; then exit 2; fi
apk=app/build/outputs/apk
main=$apk/installerLab/app-installerLab.apk
testapk=$apk/androidTest/installerLab/app-installerLab-androidTest.apk
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
"$aapt" dump badging "$main" | grep "^package: name='$pkg' " >/dev/null
"$aapt" dump badging "$testapk" | grep "^package: name='$pkg.test' " >/dev/null
mkdir -p "$checks"
if [[ ${1:-} == --panel ]]; then
  # Bind only the disposable device routes, never the operator listener.
  device reverse --no-rebind tcp:19446 tcp:19446
  trap 'device reverse --remove tcp:19446 || true' EXIT
  device reverse --no-rebind tcp:18791 tcp:18791
  trap 'device reverse --remove tcp:18791 || true; device reverse --remove tcp:19446 || true' EXIT
  device install --streaming "$main"
  device shell am start -n "$pkg/dev.emocio.MainActivity"
  python3 -B tools/runtime/onboarding-panel.py
  exit
fi
"${server[@]}" > "$checks/listeners.log" &
pid=$!
first=0
second=0
cleanup() {
  if (( first )); then device reverse --remove tcp:19446 || true; fi
  if (( second )); then device reverse --remove tcp:18791 || true; fi
  kill "$pid" 2>/dev/null || true
  wait "$pid" || true
}
trap cleanup EXIT
for port in 19446 18791; do
  curl --noproxy '*' -fs --retry 10 --retry-connrefused --retry-delay 1 "http://127.0.0.1:$port/healthz" -o /dev/null
done
kill -0 "$pid"
device reverse --no-rebind tcp:19446 tcp:19446
first=1
device reverse --no-rebind tcp:18791 tcp:18791
second=1
device install --streaming "$main"
device install --streaming "$testapk"
device shell input keyevent KEYCODE_WAKEUP
device shell wm dismiss-keyguard
exercise() {
  log="$checks/$1.log"
  echo "Running $1"
  shift
  device shell am instrument -w "$@" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" >"$log"
  grep -E 'Time:|OK \(|FAILURES|verifiedCLIs' "$log" || true
  grep -q 'OK (1 test)' "$log"
}
check_relay() {
  exercise relay -e relayCheck joint -e class 'dev.emocio.EnrollmentAndroidTest#localRelayAcceptsKeystoreIdentity'
}
if [[ "$pkg" == dev.emocio.onboardinglab ]]; then
  exercise interrupted -e installCase first -e class dev.emocio.InstallerBootTest
  # Confirm the original enrollment before the optional external package download.
  check_relay
fi
exercise setup -e installCase resume -e class dev.emocio.InstallerBootTest
if [[ "$pkg" == dev.emocio.onboardinglab ]]; then
  grep -Fx 'Linux interrupted at 4194304' "$checks/listeners.log"
  grep -Fx 'Linux resumed at 4194304' "$checks/listeners.log"
else
  check_relay
fi
device reverse --remove tcp:18791
second=0
device reverse --remove tcp:19446
first=0
exercise offline -e installCase offline -e class dev.emocio.InstallerBootTest
