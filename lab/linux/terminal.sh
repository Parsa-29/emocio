#!/bin/sh
# Dedicated guest PID 1. The only writable disk attached is terminal.ext4.
[ "$$" = 1 ] || exit 1
set -eu
stage=terminal-mount
trap 'echo "AC FAILED $stage"; sync; poweroff -f' EXIT
mount -t ext4 -o nodev,nosuid "$WORKSPACE_DEVICE" /workspace
ip link set lo up
echo "AC LINUX $(uname -m) $(uname -r)"
cd /workspace
stage=terminal-seed
if [ -f .alpine.tar.gz ]; then
    tar -xzpf .alpine.tar.gz
    mkdir -p etc/apk/keys usr/local/bin etc/profile.d
    cp .claude-key etc/apk/keys/claude-code.rsa.pub
    cat > etc/profile.d/emocio.sh <<'PROFILE'
export CLAUDE_CONFIG_DIR=/run/claude
export DISABLE_AUTOUPDATER=1 DISABLE_TELEMETRY=1
export HISTFILE=/dev/null
export PS1='alpine:\w# '
printf '%s\n' 'Emocio  /  Alpine Linux (ARM64)' 'Packages: apk add git   Claude Code: setup-claude' 'Persistent disk. Only run commands you trust.'
PROFILE
    sync
    rm .alpine.tar.gz
fi
cp /opt/setup-claude usr/local/bin/setup-claude
chmod 755 usr/local/bin/setup-claude
stage=terminal-devices
mkdir -p dev proc sys run tmp
mount -t tmpfs tmpfs dev
mkdir -p dev/pts dev/shm
chmod 1777 dev/shm
mount --bind /dev/pts dev/pts
for item in null zero full random urandom tty ptmx; do
    touch dev/"$item"
    mount --bind /dev/"$item" dev/"$item"
done
ln -s /proc/self/fd dev/fd
ln -s fd/0 dev/stdin
ln -s fd/1 dev/stdout
ln -s fd/2 dev/stderr
mount -t proc -o nosuid,nodev,noexec proc proc
mount -t sysfs -o ro,nosuid,nodev,noexec sysfs sys
mount -t tmpfs -o nosuid,nodev tmpfs run
mkdir -m 700 run/claude
cd /
stage=terminal
# Keep the relay policy private to this guest. The credential port is separate from the PTY.
python3 -B -S -c 'import sys; sys.path.insert(0, "/opt"); import tunnel, terminal; tunnel.ALLOWED = tunnel.TERMINAL; terminal.main()'
stage=terminal-shutdown
# Close only remaining jobs rooted in this terminal before unmounting.
python3 -I -S -c 'import os,signal
for item in os.listdir("/proc"):
    if item.isdigit() and int(item) > 1:
        try:
            if os.path.samefile("/proc/"+item+"/root", "/workspace"):
                os.kill(int(item), signal.SIGKILL)
        except ProcessLookupError:
            pass
        except FileNotFoundError:
            pass'
sync
for m in run sys proc dev/ptmx dev/tty dev/urandom dev/random dev/full dev/zero dev/null dev/pts dev; do
    umount "/workspace/$m"
done
umount /workspace
echo "AC STOPPED"
trap - EXIT
poweroff -f
