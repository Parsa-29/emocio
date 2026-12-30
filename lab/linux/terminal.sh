#!/bin/sh
# Dedicated guest PID 1. The only writable disk attached is terminal.ext4.
[ "$$" = 1 ] || exit 1
set -eu
stage=terminal-mount
trap 'echo "AC FAILED $stage"; sync; poweroff -f' EXIT
mount -t ext4 -o nodev,nosuid "$WORKSPACE_DEVICE" /workspace
ip link set lo up
# Native remote clients use the guest hostname as the device label.
case "$(cat /proc/sys/kernel/hostname)" in
    ''|'(none)') printf '%s\n' Emocio > /proc/sys/kernel/hostname ;;
esac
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
mkdir -m 700 run/claude run/codex
# Keep the complete verified distribution together for daemon and sandbox discovery.
mkdir -p run/emocio/codex-package
mount --bind /opt/codex-package run/emocio/codex-package
mount -o remount,bind,ro run/emocio/codex-package
ln -s codex-package/bin/codex run/emocio/codex
ln -s codex-package/codex-path/rg run/emocio/rg
ln -s codex-package/codex-resources/bwrap run/emocio/bwrap
# All CLI entry points live in a fresh tmpfs, including on existing disks.
for script in emocio agent-session; do
    cp "/opt/$script" "run/emocio/$script"
    chmod 755 "run/emocio/$script"
done
# Reuse the bundled interpreter and stdlib, with no package download.
mkdir -p run/python/bin run/python/lib/python3.12
mount --bind /usr/lib/python3.12 run/python/lib/python3.12
mount -o remount,bind,ro run/python/lib/python3.12
cp -L /usr/bin/python3.12 run/python/bin/
cp -L /usr/lib/libpython3.12.so.1.0 run/python/lib/
cp /opt/mcp.py /opt/container_check.py /opt/desk.py /opt/project_env.py /opt/portable.py /opt/project_sync.py /opt/supervisor.py /opt/dashboard.py /opt/devtools.py /opt/project-user.py /opt/harness.py run/emocio/
# Verified helpers from initrd must also be readable after dropping root.
chmod 644 run/emocio/*.py
cat > run/emocio/python3 <<'PY'
#!/bin/sh
if [ -x /usr/bin/python3 ]; then exec /usr/bin/python3 "$@"; fi
export LD_LIBRARY_PATH=/run/python/lib
exec /run/python/bin/python3.12 "$@"
PY
chmod 755 run/emocio/python3
# Use the verified guest Git when the user hasn't installed Git with apk yet.
if [ ! -x usr/bin/git ]; then
    mkdir run/git
    cp /usr/bin/git run/git/
    cp -L /usr/libexec/git-core/git-remote-https run/git/
    for lib in libpcre2-8.so.0 libcurl.so.4 libcares.so.2 libnghttp2.so.14 libidn2.so.0 libpsl.so.5 libzstd.so.1 libbrotlidec.so.1 libbrotlicommon.so.1 libunistring.so.5; do
        cp -L "/usr/lib/$lib" run/git/
    done
    cat > run/emocio/git <<'GIT'
#!/bin/sh
if [ -x /usr/bin/git ]; then exec /usr/bin/git "$@"; fi
export GIT_EXEC_PATH=/run/git LD_LIBRARY_PATH=/run/git GIT_TEMPLATE_DIR=/run/git-template
exec /run/git/git "$@"
GIT
    mkdir run/git-template
    chmod 755 run/emocio/git
fi
chroot /workspace /bin/sh -ec '
    export PATH=/bin:/usr/bin:/usr/sbin:/sbin
    mkdir -p /projects
    grep -q "^acwork:" /etc/group || addgroup -S acwork
    for u in accodex acclaude acproject; do
        id "$u" >/dev/null 2>&1 || adduser -D -H -G acwork -h "/run/$u" -s /bin/sh "$u"
        [ "$(id -u "$u")" -gt 0 ]
        mkdir -m 700 "/run/$u"
        chown "$u":acwork "/run/$u"
    done
    mkdir -m 750 /run/acmcp
    chown acproject:acwork /run/acmcp
'
if [ ! -e projects/.active ] && [ ! -e projects/starter ]; then
    chroot /workspace /bin/sh -c 'export PATH=/run/emocio:/usr/bin:/bin:/usr/sbin:/sbin; exec /run/emocio/emocio prepare' >/dev/null
fi
cat > etc/profile.d/emocio-tools.sh <<'PROFILE'
export PATH="/run/emocio:$PATH"
export CODEX_HOME=/run/codex
printf "%s\\n" "Studio: emocio help  |  Project: $(emocio where 2>/dev/null || echo none)"
PROFILE
cd /
stage=terminal
python3 -I -B -S /opt/container_check.py server </dev/null >/dev/null 2>&1 &
checker=$!
# Keep the relay policy private to this guest. The credential port is separate from the PTY.
python3 -B -S -c 'import sys; sys.path.insert(0, "/opt"); import tunnel, terminal; tunnel.ALLOWED = tunnel.TERMINAL; terminal.main()'
stage=terminal-shutdown
kill "$checker" 2>/dev/null || true
wait "$checker" 2>/dev/null || true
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
for m in run/python/lib/python3.12 run/emocio/codex-package run sys proc dev/ptmx dev/tty dev/urandom dev/random dev/full dev/zero dev/null dev/pts dev; do
    umount "/workspace/$m"
done
umount /workspace
echo "AC STOPPED"
trap - EXIT
poweroff -f
