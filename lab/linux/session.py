"""Bounded commands between Android and the in-guest services. Never echo RPC data."""
from http.client import HTTPResponse
import math
import os
import queue
import select
import signal
import socket
import subprocess
import threading
import time
import tty


def ping_docker():
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(5)
        sock.connect("/run/docker.sock")
        sock.sendall(b"GET /_ping HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
        with HTTPResponse(sock) as response:
            response.begin()
            if response.status != 200 or response.read() != b"OK":
                raise RuntimeError("Docker ping failed")


class Trial:
    def __init__(self, client, proxy, repo, emit):
        self.client, self.proxy, self.repo, self.emit = client, proxy, repo, emit
        self.authenticated = False
        self.saving = threading.Lock()
        self.stopping = False
        self.projects = None
        self.cancel_project = threading.Event()

    def stop(self):
        # Only wait for a publication already in flight. The model and Docker
        # have no access to the volume when they are interrupted.
        with self.saving:
            self.stopping = True
        self.cancel_project.set()
        if self.projects is not None:
            self.projects.stop()

    def execute(self, command):
        if command.startswith("PROJECT ") and self.projects is not None:
            self.projects.execute(command, self.authenticated, self.cancel_project)
        elif command == "PROBE":
            import tunnel
            self.emit("AC ONLINE" if tunnel.probe(self.proxy) else "AC OFFLINE")
        elif command == "LOGIN" and not self.authenticated:
            try:
                ok = self.client.login(lambda code: self.emit("AC CODE " + code))
                self.authenticated = ok and self.client.signed_in()
                if self.client.cancel.is_set() is True:
                    if not self.client.logout():
                        raise RuntimeError("cancel failed")
                    self.authenticated = False
                    self.emit("AC SIGNED_OUT")
                else:
                    self.emit("AC SIGNED_IN" if self.authenticated else "AC LOGIN_ERROR")
            except Exception:
                self.emit("AC LOGIN_ERROR")
        elif command == "LOGOUT":
            if not self.client.logout():
                raise RuntimeError("logout failed")
            self.authenticated = False
            self.emit("AC SIGNED_OUT")
        elif command == "RUN" and self.authenticated:
            try:
                original = self.repo.pending()
                candidate = self.client.solve(original)
            except Exception:
                self.emit("AC TASK_ERROR")
                return
            try:
                with self.saving:
                    if not self.stopping:
                        self.repo.apply(candidate)
                        self.emit(self.repo.evidence())
            except Exception:
                self.emit("AC RESULT_ERROR")
        else:
            raise ValueError("unexpected command")


def emit(line):
    print(line, flush=True)


def frames(previous, block):
    parts = (previous + block).split(b"\n")
    if any(len(part) > 16384 for part in parts):
        raise ValueError("invalid command")
    return [part.strip().decode("ascii") for part in parts[:-1]], parts[-1]


def control(serial, client, proxy, repo):
    events = queue.Queue()
    trial = Trial(client, proxy, repo, events.put)
    from projects import Projects
    trial.projects = Projects(proxy, client, events.put)
    ping_docker()
    emit("AC READY")
    emit(repo.evidence())
    active = None
    next_check = time.monotonic() + 20

    def run(command):
        try:
            trial.execute(command)
        except Exception:
            events.put("AC FAILED command")
        finally:
            events.put(None)

    def start(command):
        nonlocal active, expires
        active = "PROJECT" if command.startswith("PROJECT ") else command
        expires = time.monotonic() + {"LOGIN": 960, "RUN": 420, "PROJECT": 600}.get(active, 60)
        if active == "PROJECT":
            trial.cancel_project.clear()
        if command == "LOGIN":
            client.cancel.clear()
        threading.Thread(target=run, args=(command,), daemon=True).start()

    expires = 0
    inputs = select.poll()
    inputs.register(serial, select.POLLIN)
    # Only the Agent consumes server output. Unread notifications must not
    # wake the idle loop, but a disconnected server still ends the session.
    inputs.register(client.server.stdout, select.POLLHUP)
    start("PROBE")
    buffer = b""
    while client.server.poll() is None:
        while not events.empty():
            event = events.get()
            if event is None:
                active = None
            else:
                emit(event)
        now = time.monotonic()
        if active and now >= expires:
            raise TimeoutError()
        if now >= next_check:
            ping_docker()
            if not active:
                signal.alarm(40)
                try:
                    if client.signed_in() != trial.authenticated:
                        raise RuntimeError("account changed")
                finally:
                    signal.alarm(0)
            emit("AC ALIVE")
            next_check = now + 20
        # Workers enqueue replies without a file descriptor. Only check their
        # queue every 250 ms while active, otherwise wait for the heartbeat.
        remaining_ms = max(0, math.ceil((next_check - time.monotonic()) * 1000))
        ready = inputs.poll(min(250, remaining_ms) if active else remaining_ms)
        if not ready:
            continue
        if serial not in dict(ready):
            raise RuntimeError("Codex exited")
        commands, buffer = frames(buffer, os.read(serial, 4096))
        for command in commands:
            if command == "STOP":
                trial.stop()
                return
            if command == "CANCEL_PROJECT":
                if active == "PROJECT":
                    trial.cancel_project.set()
                continue
            if command == "CANCEL":
                if active == "LOGIN":
                    client.cancel.set()
                continue
            if active:
                # A prompt UI reply can race the completion marker queued immediately
                # after its terminal event. Never start another worker concurrently.
                if events.get(timeout=1) is not None:
                    raise ValueError("busy")
                active = None
            start(command)
        # Drop references to a command containing a token or prompt promptly.
        command = commands = None
    raise RuntimeError("Codex exited")


def main():
    from workspace import Workspace, container_check
    from agent import Agent
    import tunnel

    home = "/home/codex-lab"
    version = subprocess.check_output(["codex", "--version"], timeout=90,
        user=65534, group=65534, extra_groups=[], cwd=home,
        env={"HOME": home, "CODEX_HOME": home + "/.codex",
             "PATH": "/usr/local/bin:/usr/bin:/bin"}, text=True,
        stdin=subprocess.DEVNULL, stderr=subprocess.DEVNULL).strip()
    if version != "codex-cli 0.180.0":
        raise RuntimeError("unexpected Codex version")
    emit("AC CODEX " + version)
    repo = Workspace()
    # Negative control exercises the same isolated runner before spending a model turn.
    container_check(repo.original.decode(), expected="500 500")
    serial = os.open("/dev/ttyAMA0", os.O_RDWR | os.O_NOCTTY)
    tty.setraw(serial)
    proxy = tunnel.start()
    client = Agent(proxy)
    try:
        if client.initialize():
            raise RuntimeError("unexpected credentials at boot")
        control(serial, client, proxy, repo)
    finally:
        client.close()
        os.close(serial)


if __name__ == "__main__":
    main()
