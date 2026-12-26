"""Interactive PTY for the dedicated terminal VM. Never print terminal data."""
from contextlib import ExitStack, suppress
import errno
import os
import select
import signal
import socket
import struct
import termios
import time
import tty

import claude_sync


HEADER = struct.Struct("!BI")
INPUT, RESIZE, OUTPUT = 1, 2, 3
LIMIT = 16384
HEARTBEAT = 20


def environment(proxy):
    return {
        "HOME": "/root", "USER": "root", "LOGNAME": "root", "SHELL": "/bin/ash",
        "LANG": "C.UTF-8", "TERM": "xterm-256color", "HISTFILE": "/dev/null",
        "CLAUDE_CONFIG_DIR": "/run/claude",
        "PATH": "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "HTTPS_PROXY": proxy, "https_proxy": proxy, "HTTP_PROXY": proxy, "http_proxy": proxy,
        "NO_PROXY": "127.0.0.1,localhost,::1", "no_proxy": "127.0.0.1,localhost,::1",
    }


def consume(buffer, master, pending):
    while len(buffer) >= HEADER.size:
        kind, length = HEADER.unpack_from(buffer)
        if not ((kind == INPUT and 0 < length <= LIMIT) or (kind == RESIZE and length == 4)):
            raise ValueError("invalid terminal frame")
        end = HEADER.size + length
        if len(buffer) < end:
            return
        if kind == INPUT:
            pending.extend(buffer[HEADER.size:end])
        else:
            cols, rows = struct.unpack_from("!HH", buffer, HEADER.size)
            if cols and rows:
                termios.tcsetwinsize(master, (rows, cols))
        del buffer[:end]


def relay(serial, port, master, exited):
    for fd in (serial, port, master):
        os.set_blocking(fd, False)
    control = b""
    buffer, to_shell, to_android = bytearray(), bytearray(), bytearray()
    connected = False
    retry = 0
    drain_until = None
    print("AC READY", flush=True)
    heartbeat = time.monotonic() + HEARTBEAT
    while True:
        now = time.monotonic()
        if now >= heartbeat:
            print("AC ALIVE", flush=True)
            heartbeat = now + HEARTBEAT

        # At most one output frame and a bounded input queue. Keep checking
        # serial and the shell pidfd even while either side is backpressured.
        reads, writes = [serial], []
        deadline = heartbeat
        if drain_until is None:
            reads.append(exited)
        elif now >= drain_until:
            return
        else:
            deadline = min(deadline, drain_until)
        if not to_android:
            reads.append(master)
        if to_shell and drain_until is None:
            writes.append(master)
        if now < retry:
            deadline = min(deadline, retry)
        else:
            if drain_until is None and len(to_shell) < LIMIT:
                reads.append(port)
            if to_android:
                writes.append(port)
        readable, writable, _ = select.select(reads, writes, [], deadline - now)
        if serial in readable:
            chunk = os.read(serial, 256)
            lines = (control + chunk).split(b"\n")
            if not chunk or any(line.strip() == b"STOP" for line in lines[:-1]):
                return
            control = lines[-1]
            if len(control) > 256:
                raise ValueError("invalid control line")

        try:
            if port in writable:
                count = os.write(port, to_android)
                if not count:
                    raise OSError(errno.EIO, "terminal port closed")
                connected = True
                del to_android[:count]
            if port in readable:
                chunk = os.read(port, LIMIT)
                if not chunk:
                    raise OSError(errno.EIO, "terminal port closed")
                connected = True
                buffer.extend(chunk)
                consume(buffer, master, to_shell)
        except BlockingIOError:
            pass
        except OSError as error:
            # A virtio port may exist before Android connects its backend.
            if connected or error.errno != errno.EIO:
                raise
            retry = time.monotonic() + 0.1

        try:
            if master in readable:
                chunk = os.read(master, LIMIT)
                if not chunk:
                    return
                to_android.extend(HEADER.pack(OUTPUT, len(chunk)))
                to_android.extend(chunk)
            if master in writable:
                del to_shell[:os.write(master, to_shell)]
        except BlockingIOError:
            pass
        except OSError as error:
            if error.errno == errno.EIO:  # Last slave closed on Linux.
                return
            raise
        if exited in readable:
            # Drain the last output without waiting on detached background jobs.
            drain_until = time.monotonic() + 0.25


def login(channel):
    # The parent starts the threaded proxy after forkpty. Its socket closes
    # on successful exec, so no shell command or output can signal readiness.
    try:
        with channel.makefile("rb") as stream:
            proxy = stream.readline(128).decode("ascii").strip()
        if not proxy:
            raise ValueError("missing proxy")
        signal.signal(signal.SIGPIPE, signal.SIG_DFL)
        termios.tcsetwinsize(0, (24, 80))
        os.chroot("/workspace")
        os.chdir("/root")
        os.execve("/bin/ash", ["ash", "-l"], environment(proxy))
    finally:
        with suppress(OSError):
            channel.sendall(b"failed")
        os._exit(1)


def run(serial, port):
    import tunnel
    parent, child = socket.socketpair()
    with parent, child, ExitStack() as cleanup:
        pid, master = os.forkpty()
        if pid == 0:
            parent.close()
            login(child)
        child.close()
        try:
            claude_sync.start(cleanup)
            parent.sendall(tunnel.start().encode("ascii") + b"\n")
            if parent.recv(1):
                raise RuntimeError("terminal login failed")
            exited = os.pidfd_open(pid)
            try:
                relay(serial, port, master, exited)
            finally:
                os.close(exited)
        finally:
            # The unreaped session leader still owns its PID. Hang up both
            # the foreground job and the shell. Guest PID 1 handles daemons.
            with suppress(OSError):
                foreground = os.tcgetpgrp(master)
                if foreground > 1 and foreground != pid:
                    os.killpg(foreground, signal.SIGHUP)
            os.close(master)
            with suppress(ProcessLookupError):
                os.killpg(pid, signal.SIGHUP)
            deadline = time.monotonic() + 1
            while not os.waitpid(pid, os.WNOHANG)[0]:
                if time.monotonic() >= deadline:
                    os.killpg(pid, signal.SIGKILL)
                    os.waitpid(pid, 0)
                    break
                time.sleep(0.02)


def main():
    with open("/dev/ttyAMA0", "r+b", buffering=0) as serial:
        tty.setraw(serial.fileno(), termios.TCSANOW)
        with open("/dev/vport0p2", "r+b", buffering=0) as port:
            run(serial.fileno(), port.fileno())


if __name__ == "__main__":
    main()
