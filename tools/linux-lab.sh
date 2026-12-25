#!/usr/bin/env bash
# Run only on the dedicated AVD. The guest has no shared folders or network adapter.
set -euo pipefail
cd "$(dirname "$0")/.."
serial=${1:?Usage: tools/linux-lab.sh emulator-5580 [--reuse]}
mode=${2:-}
[[ $# -le 2 && ( -z "$mode" || "$mode" == --reuse ) && "$serial" =~ ^emulator-[0-9]+$ ]] || exit 2
device() { adb -s "$serial" "$@"; }
avd=$(device emu avd name | tr -d '\r' | sed -n '1p')
if [[ "$avd" != Emocio_API_36 || $(device shell getprop ro.kernel.qemu) != 1 ||
      $(device shell getprop ro.product.cpu.abi) != arm64-v8a ]]; then
    echo "Select the Emocio_API_36 ARM64 emulator." >&2
    exit 2
fi
device shell run-as dev.emocio id >/dev/null
remote=/data/local/tmp/emocio-lab-v1
mkdir -p build/linux
cd build/linux
lab=../../lab/linux
# A setup failure or timeout must not leave the previous pass on refresh.
device shell "run-as dev.emocio sh -c 'mkdir -p files && : >files/linux-lab.txt'"
: >linux-lab.txt
: >vm.log

if [[ -z "$mode" ]]; then
    python3 -B "$lab/prepare.py"
    python3 -B "$lab/image.py"
    device shell "mkdir -p $remote/q $remote/home $remote/temp"
    device push -Z q.tar Image linux.ext4 "$remote/"
    device shell "cd $remote && tar -xf q.tar -C q"
else
    python3 -B "$lab/image.py" --initrd-only
fi
device push initrd "$lab/boot.sh" "$remote/"
SECONDS=0
device shell -T "cd $remote && timeout 420 sh boot.sh" 2>&1 | tee vm.log
echo "VM elapsed $SECONDS s"
python3 -B "$lab/report.py" vm.log > linux-lab.txt
device shell -T "run-as dev.emocio sh -c 'cat >files/linux-lab.next && mv files/linux-lab.next files/linux-lab.txt'" < linux-lab.txt
device exec-out run-as dev.emocio cat files/linux-lab.txt | cmp - linux-lab.txt
cat linux-lab.txt
grep -qx git=pass linux-lab.txt
grep -qx docker=pass linux-lab.txt
grep -qx codex=server linux-lab.txt
