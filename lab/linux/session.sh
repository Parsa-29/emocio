#!/bin/sh
[ "$$" = 1 ] || exit 1
# PID 1 on the disposable guest OS. Only the workspace survives a restart.
exec </dev/null 2>/dev/null
/bin/busybox --install -s
export PATH=/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin HOME=/root GIT_PAGER=cat
export DOCKER_HOST=unix:///run/docker.sock
set -eu
stage=linux
trap 'echo "AC FAILED $stage"; poweroff -f' EXIT
mkdir -p /root /tmp /dev/pts /dev/shm /run /home /workspace
chmod 1777 /tmp
mount -t devpts devpts /dev/pts
mount -t tmpfs tmpfs /dev/shm
mount -t tmpfs tmpfs /run
mount -t tmpfs -o nodev,nosuid,mode=0755 tmpfs /home
mount -t cgroup2 none /sys/fs/cgroup
mount --make-rprivate /
stage=workspace
case " $(cat /proc/cmdline) " in
    *" emocio.terminal=1 "*) exec /bin/sh /opt/terminal.sh ;;
esac
mount -t ext4 -o nodev,nosuid,sync "$WORKSPACE_DEVICE" /workspace
stage=linux
ln -s /proc/self/fd /dev/fd
ip link set lo up
kernel="$(uname -m) $(uname -r)"
[ "$kernel" = "aarch64 6.12.123-0-virt" ]
echo "AC LINUX $kernel"

stage=git
# Keep this throwaway health check outside the user's persistent repository.
git init -q -b main /work
cd /work
echo "Emocio" > sample.txt
git add sample.txt
git -c user.name=Emocio -c user.email=lab@example.invalid commit -qm "Create local sample"
commit=$(git rev-parse --verify 'HEAD^{commit}')
[ "${#commit}" = 40 ]
case "$commit" in *[!0-9a-f]*) exit 1 ;; esac
echo "AC GIT $commit"
cd /

wait_for_daemon() {
    for i in $(seq 1 120); do
        kill -0 "$1"
        grep -q "$2" "$3" && return 0
        sleep 1
    done
    return 1
}

# Start containerd separately to avoid dockerd's startup deadline under TCG.
stage=containerd
containerd --address /run/containerd/containerd.sock >/run/containerd.log 2>&1 &
wait_for_daemon "$!" 'successfully booted' /run/containerd.log
echo "containerd ready"
stage=docker
dockerd --containerd=/run/containerd/containerd.sock --group=root \
    --iptables=false --ip6tables=false --bridge=none --ip-forward=false --ip-masq=false \
    --storage-driver=vfs --host="$DOCKER_HOST" --exec-opt native.cgroupdriver=cgroupfs \
    >/run/dockerd.log 2>&1 &
wait_for_daemon "$!" 'API listen' /run/dockerd.log
echo "Docker socket ready"
stage=docker-version
engine=$(timeout 90 docker version --format '{{.Server.Version}}')
[ "$engine" = "28.3.3" ]
stage=docker-import
timeout 120 docker import /opt/python.tar emocio-python:local >/dev/null
echo "Local container image imported"
stage=docker-run
answer=$(timeout 120 docker run --rm --pull never --network none --read-only --user 65534:65534 \
    --cap-drop ALL --security-opt no-new-privileges emocio-python:local \
    /usr/bin/python3.12 -I -S -B -c 'print(sum(range(1, 101)))')
[ "$answer" = "5050" ]
echo "AC DOCKER $engine"

stage=codex
mkdir -m 700 /home/codex-lab /home/codex-lab/.codex
chown 65534:65534 /home/codex-lab /home/codex-lab/.codex
stage=session
python3 -B -S /opt/codex_check.py
stage=shutdown
sync
umount /workspace
echo "AC STOPPED"
trap - EXIT
poweroff -f
