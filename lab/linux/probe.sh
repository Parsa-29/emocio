#!/bin/sh
# PID 1 in a disposable VM with no external network or shared host directories.
/bin/busybox --install -s
export PATH=/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin HOME=/root GIT_PAGER=cat
export DOCKER_HOST=unix:///run/docker.sock
set -eu
mkdir -p /root /tmp /dev/pts /dev/shm /run
chmod 1777 /tmp
mount -t devpts devpts /dev/pts
mount -t tmpfs tmpfs /dev/shm
mount -t tmpfs tmpfs /run
mount -t cgroup2 none /sys/fs/cgroup
mount --make-rprivate /
ln -s /proc/self/fd /dev/fd
ip link set lo up
echo "LAB BOOT $(uname -m) $(uname -r)"

git_probe() {
    git --version
    git init -q -b main /work
    cd /work
    git config user.name Emocio
    git config user.email lab@example.invalid
    cp /opt/shipping.py .
    git add shipping.py
    git commit -qm 'Reproduce the free shipping boundary'
    sed -i 's/total > 10000/total >= 10000/' shipping.py
    git commit -qam 'Include the cutoff in free shipping'
    git diff --no-color HEAD^ HEAD -- shipping.py
    git diff --exit-code HEAD
    head=$(git rev-parse HEAD)
    echo "LAB COMMIT $head"
}

verify() {
    docker run --rm --pull never --network none --read-only --user 65534:65534 \
        --cap-drop ALL --security-opt no-new-privileges \
        -v /opt/verify.py:/verify.py:ro -v "$1:/shipping.py:ro" \
        emocio-python:local /usr/bin/python3.12 -I -S -B /verify.py /shipping.py
}

docker_probe() {
    # Spawning containerd inside dockerd can exceed its startup timeout under TCG.
    containerd --address /run/containerd/containerd.sock >/tmp/containerd.log 2>&1 &
    pid=$!
    for i in $(seq 1 120); do
        grep -q 'successfully booted' /tmp/containerd.log && break
        kill -0 "$pid"
        sleep 1
    done
    dockerd --containerd=/run/containerd/containerd.sock --group=root --iptables=false --ip6tables=false --bridge=none \
        --ip-forward=false --ip-masq=false --storage-driver=vfs --host="$DOCKER_HOST" \
        --exec-opt native.cgroupdriver=cgroupfs >/tmp/dockerd.log 2>&1 &
    pid=$!
    for i in $(seq 1 120); do
        grep -q 'API listen' /tmp/dockerd.log && break
        kill -0 "$pid"
        sleep 1
    done
    engine=$(docker version --format '{{.Server.Version}}')
    echo "LAB ENGINE $engine"
    docker import /opt/python.tar emocio-python:local
    rc=0
    before=$(verify /opt/shipping.py) || rc=$?
    echo "Baseline ($rc) $before"
    [ "$rc" = 1 ] && [ "$before" = 'FAIL 10000 expected=0 got=500' ] || exit 1
    echo "LAB RED $before"
    after=$(verify /work/shipping.py)
    [ "$after" = 'PASS 6' ]
    echo "LAB GREEN $after"
}

cli_probe() {
    mkdir -p /home/codex-lab
    chown 65534:65534 /home/codex-lab
    su -s /bin/sh nobody -c '
        set -e
        export HOME=/home/codex-lab CODEX_HOME=/home/codex-lab/.codex
        mkdir -m 700 "$CODEX_HOME"
        version=$(codex --version)
        codex exec --help >/dev/null
        echo "LAB CLI $version"
        cd "$HOME"
        if timeout 90 python3 -I -B -S /opt/codex_check.py; then
            echo "LAB RPC initialized signed-out"
        else
            echo "LAB RPC_FAILED"
        fi
    '
}

# Each probe runs in its own process so a failure leaves the other checks runnable.
set +e
(set -e; git_probe)
[ "$?" = 0 ] || echo 'LAB GIT_FAILED'
(set -e; docker_probe)
if [ "$?" != 0 ]; then
    tail -4 /tmp/containerd.log
    tail -10 /tmp/dockerd.log
    echo 'LAB DOCKER_FAILED'
fi
(set -e; cli_probe)
[ "$?" = 0 ] || echo 'LAB CLI_FAILED'
echo 'LAB END'
poweroff -f
