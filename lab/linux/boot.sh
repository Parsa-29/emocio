#!/system/bin/sh
set -eu
cd /data/local/tmp/emocio-lab-v1
export HOME="$PWD/home" TMPDIR="$PWD/temp" QEMU_MODULE_DIR="$PWD/q/usr/lib/qemu"
exec ./q/lib/ld-musl-aarch64.so.1 --library-path "$PWD/q/lib:$PWD/q/usr/lib" "$PWD/q/usr/bin/qemu-system-aarch64" \
  -nodefaults -display none -monitor none -serial stdio -no-reboot \
  -machine virt,gic-version=3 -accel tcg,thread=multi -cpu cortex-a72 -smp 2 -m 1536 \
  -nic none -kernel Image -initrd initrd -append 'console=ttyAMA0 earlycon panic=1 loglevel=4' \
  -device virtio-rng-device -drive file=linux.ext4,if=none,id=os,format=raw,snapshot=on \
  -device virtio-blk-device,drive=os
