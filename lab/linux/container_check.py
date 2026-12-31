"""A one-purpose test runner. Never expose the Docker socket inside the terminal."""
import os
from pathlib import Path
import socket
import stat
import subprocess
import sys
import time

LIMIT = 65536
SOCKET = '/run/ac-test.sock'
IMAGE = 'emocio-python:local'


def source(folder):
    parts = []
    for name in ('sample.py', 'check.py'):
        with os.fdopen(os.open(folder / name, os.O_NOFOLLOW | os.O_RDONLY | os.O_NONBLOCK), 'rb') as f:
            info = os.fstat(f.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                raise ValueError()
            data = f.read(16385)
            if not 0 < len(data) <= 16384:
                raise ValueError()
            parts.append(data.decode('utf-8'))
    # A minimal image has no writable project mount. Load the reviewed module from stdin.
    return ("import sys\nsample=sys.modules['sample']=type(sys)('sample')\n"
            f"exec({parts[0]!r},sample.__dict__)\nexec({parts[1]!r})\n").encode()


def valid(data):
    return 0 < len(data) <= LIMIT and b'\0' not in data


def command():
    return ['docker','run','--name','ac-check','--rm','-i','--pull','never','--network','none',
            '--read-only','--user','65534:65534','--cap-drop','ALL','--security-opt','no-new-privileges',
            '--memory','128m','--cpus','0.35','--pids-limit','32','--log-driver','none',
            IMAGE,'/usr/bin/python3.12','-I','-S','-B','-']


def invoke(cmd, data=b'', timeout=90):
    return subprocess.run(cmd, input=data, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                          timeout=timeout).returncode == 0


def launch(cmd, path, marker):
    with open(path, 'wb') as log:
        proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=log, stderr=log)
    for _ in range(240):
        if proc.poll() is not None:
            break
        if marker in Path(path).read_bytes():
            return
        time.sleep(.5)
    raise RuntimeError()


def start():
    launch(['containerd','--address','/run/containerd/containerd.sock'],
           '/run/containerd.log', b'successfully booted')
    launch(['dockerd','--containerd=/run/containerd/containerd.sock','--group=root',
            '--iptables=false','--ip6tables=false','--bridge=none','--ip-forward=false',
            '--ip-masq=false','--storage-driver=vfs','--host=unix:///run/docker.sock',
            '--exec-opt','native.cgroupdriver=cgroupfs'], '/run/dockerd.log', b'API listen')
    if not invoke(['docker','import','/opt/python.tar',IMAGE]):
        raise RuntimeError()


def serve():
    ready = False
    failed = False
    with socket.socket(socket.AF_UNIX) as server:
        address = '/workspace' + SOCKET
        server.bind(address)
        os.chmod(address, 0o600)
        server.listen(1)
        while True:
            channel, _ = server.accept()
            with channel:
                try:
                    channel.settimeout(8)
                    data = channel.makefile('rb').read(LIMIT + 1)
                    if not valid(data) or failed:
                        channel.sendall(b'UNAVAILABLE')
                        continue
                    if not ready:
                        failed = True
                        start()
                        ready, failed = True, False
                    try:
                        result = invoke(command(), data, timeout=60)
                        channel.sendall(b'PASS' if result else b'FAILED')
                    except subprocess.TimeoutExpired:
                        invoke(['docker','rm','-f','ac-check'], timeout=20)
                        channel.sendall(b'TIMEOUT')
                except (OSError, RuntimeError, subprocess.SubprocessError):
                    continue


def client():
    try:
        data = source(Path.cwd())
        if not valid(data):
            raise ValueError()
        print('Checking sample.py and check.py in offline Docker…', flush=True)
        with socket.socket(socket.AF_UNIX) as channel:
            channel.settimeout(450)
            channel.connect(SOCKET)
            channel.sendall(data)
            channel.shutdown(socket.SHUT_WR)
            result = channel.makefile('rb').read(16)
        if result == b'PASS':
            print('Docker check passed')
            return 0
        if result == b'FAILED':
            print('Test or container failed')
        else:
            print('Container unavailable or timed out. Restart Linux before retrying.')
    except (OSError, ValueError):
        print('Check the terminal and two regular UTF-8 files up to 16 KiB each.')
    return 1


if __name__ == '__main__':
    if sys.argv[1:] == ['client']:
        sys.exit(client())
    if sys.argv[1:] == ['server']:
        serve()
