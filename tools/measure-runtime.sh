#!/bin/sh
# Run from the top of the main report with no dialogs or jobs in progress.
set -eu
serial=${1:?Pass the dedicated Emocio_API_36 emulator serial}
case "$serial" in emulator-[0-9]*) ;; *) exit 2 ;; esac
target() { adb -s "$serial" "$@"; }
test "$(target emu avd name | head -1 | tr -d '\r')" = Emocio_API_36
focused() {
    target shell dumpsys window | grep -E 'mCurrentFocus=.*dev\.emocio/.*MainActivity' >/dev/null
}
focused || { echo "Open the Emocio report first." >&2; exit 2; }
uptime
target shell dumpsys SurfaceFlinger | grep 'GLES:' | head -1
target shell ps -eo PID,PCPU,RSS,NAME | grep -E ' (libloader.so|dev.emocio)$'
for trial in 1 2; do
    target shell 'dumpsys gfxinfo dev.emocio reset >/dev/null
        for n in 1 2; do
            input swipe 482 1828 482 672 450
            sleep 0.25
            input swipe 482 672 482 1828 450
            sleep 0.25
        done
        sleep 1'
    focused || { echo "Interrupted benchmark" >&2; exit 3; }
    target shell dumpsys gfxinfo dev.emocio |
        grep -E 'Total frames|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile|Number Slow UI' |
        head -8
done
uptime
