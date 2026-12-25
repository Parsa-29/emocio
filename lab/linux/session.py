"""Keep an offline Codex app-server alive alongside the guest Docker daemon."""
from http.client import HTTPResponse
import signal
import socket
import subprocess
import time

from codex_protocol import check, request


def ping_docker():
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(5)
        sock.connect("/run/docker.sock")
        sock.sendall(b"GET /_ping HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
        with HTTPResponse(sock) as response:
            response.begin()
            if response.status != 200 or response.read() != b"OK":
                raise RuntimeError("Docker ping failed")


def monitor(server):
    # Bound blocking stdio reads. A timeout exits to PID 1's failure trap.
    signal.alarm(90)
    try:
        check(server)
        seq = 3
        while True:
            ping_docker()
            if server.poll() is not None:
                raise RuntimeError("Codex exited")
            signal.alarm(0)
            print("AC READY" if seq == 3 else "AC ALIVE", flush=True)
            time.sleep(20)
            signal.alarm(15)
            reply = request(server, seq, "account/read", {"refreshToken": False})
            if "account" not in reply or reply["account"] is not None:
                raise RuntimeError("unexpected account")
            seq += 1
    finally:
        signal.alarm(0)


def main():
    # Only this monitor needs the root-only Docker socket. Codex inherits no credentials.
    home = "/home/codex-lab"
    options = dict(user=65534, group=65534, extra_groups=[], cwd=home,
                   env={"HOME": home, "CODEX_HOME": home + "/.codex",
                        "PATH": "/usr/local/bin:/usr/bin:/bin"},
                   text=True, stderr=subprocess.DEVNULL)
    version = subprocess.check_output(["codex", "--version"], timeout=90,
                                      stdin=subprocess.DEVNULL, **options).strip()
    if version != "codex-cli 0.180.0":
        raise RuntimeError("unexpected Codex version")
    print("AC CODEX", version, flush=True)
    with subprocess.Popen(["codex", "app-server"], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, **options) as server:
        try:
            monitor(server)
        finally:
            server.kill()


if __name__ == "__main__":
    main()
