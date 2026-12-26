"""Private, optional credential channel for the terminal VM only."""
from contextlib import ExitStack
import errno
import json
import os
import select
import stat
import struct
import threading
import time

DIRECTORY = "/workspace/run/claude"
MOUNTINFO = "/proc/self/mountinfo"
NAME = ".credentials.json"
SIZE = struct.Struct("!I")
LIMIT = 65536
DISABLED = 0xffffffff
COMPLETE = 0xfffffffe
TIMEOUT = 3
POLL = 0.5


def open_port():
    return os.open("/dev/vport0p3", os.O_RDWR | os.O_NONBLOCK)


def read_exact(fd, length, deadline, connecting=False):
    data = bytearray()
    while len(data) < length:
        left = deadline - time.monotonic()
        if left <= 0 or not select.select([fd], [], [], left)[0]:
            raise TimeoutError()
        try:
            chunk = os.read(fd, length - len(data))
        except BlockingIOError:
            continue
        except OSError as error:
            if error.errno != errno.EIO:
                raise
            chunk = b""
        if not chunk:
            # Virtio may signal a hangup until Android connects its backend.
            if not connecting or data:
                raise EOFError()
            time.sleep(0.05)
        data.extend(chunk)
    return bytes(data)


def write_all(fd, data, deadline, connecting=False):
    pending = memoryview(data)
    while pending:
        left = deadline - time.monotonic()
        if left <= 0 or not select.select([], [fd], [], left)[1]:
            raise TimeoutError()
        try:
            sent = os.write(fd, pending)
        except BlockingIOError:
            continue
        except OSError as error:
            if not connecting or error.errno != errno.EIO:
                raise
            time.sleep(0.05)
            continue
        if not sent:
            raise EOFError()
        pending = pending[sent:]


def send_and_confirm(fd, frame, deadline):
    write_all(fd, frame, deadline)
    if read_exact(fd, 1, deadline) != b"\x01":
        raise OSError()


def on_tmpfs(directory):
    dev = os.fstat(directory).st_dev
    device = f"{os.major(dev)}:{os.minor(dev)}"
    with open(MOUNTINFO) as mounts:
        for line in mounts:
            mount, _, fs = line.partition(" - ")
            if mount.split()[2:5] == [device, "/", "/workspace/run"] and fs.startswith("tmpfs "):
                return True
    return False


def oauth(data):
    """None for incomplete/unsafe input, empty bytes for a logged-out account."""
    try:
        value = json.loads(data.decode("utf-8"))
        if not isinstance(value, dict):
            return None
        login = value.get("claudeAiOauth")
        token = login.get("accessToken") if isinstance(login, dict) else None
        if not isinstance(token, str) or not token.strip():
            return b""
        if len(value) == 1:
            return data
        only_login = json.dumps({"claudeAiOauth": login}, separators=(",", ":"), ensure_ascii=False)
        result = only_login.encode("utf-8")
        return result if len(result) <= LIMIT else None
    except (ValueError, RecursionError):
        return None


def snapshot(directory):
    # Only a missing entry means logout. Ignore partial writes and unsafe files.
    try:
        fd = os.open(NAME, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
    except FileNotFoundError:
        return b""
    with os.fdopen(fd, "rb") as source:
        info = os.fstat(fd)
        if (not stat.S_ISREG(info.st_mode) or info.st_dev != os.fstat(directory).st_dev
                or info.st_nlink != 1 or not 0 < info.st_size <= LIMIT):
            return None
        data = source.read(LIMIT + 1)
        if len(data) == info.st_size:
            return oauth(data)
    return None


def watch(port, directory, saved, stop):
    while True:
        final = stop.wait(POLL)
        try:
            current = snapshot(directory)
        except OSError:
            current = None
        deadline = time.monotonic() + TIMEOUT
        try:
            if current is not None and current != saved:
                send_and_confirm(port, SIZE.pack(len(current)) + current, deadline)
                saved = current
            if final:
                # Only a verified final snapshot authorizes the next restore.
                if current is not None:
                    send_and_confirm(port, SIZE.pack(COMPLETE), deadline)
                return
        except (OSError, EOFError):
            # A failed update must never be followed by a completion marker.
            return


def start(cleanup):
    """Restore before releasing login. Flush once after the shell exits."""
    with ExitStack() as opened:
        try:
            port = open_port()
            opened.callback(os.close, port)
            os.set_blocking(port, False)
            deadline = time.monotonic() + TIMEOUT
            # Have Android wait until the virtio driver has opened this port.
            write_all(port, b"C", deadline, connecting=True)
            size, = SIZE.unpack(read_exact(port, SIZE.size, deadline, connecting=True))
            if size == DISABLED or size > LIMIT:
                return
            data = read_exact(port, size, deadline)
            directory = os.open(DIRECTORY, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            opened.callback(os.close, directory)
            if not on_tmpfs(directory):
                return
            restore = oauth(data) if data else b""
            if restore is None:
                return
            if restore:
                tmp = NAME + ".restore"
                fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=directory)
                with os.fdopen(fd, "wb") as target:
                    target.write(restore)
                os.replace(tmp, NAME, src_dir_fd=directory, dst_dir_fd=directory)
        except (OSError, EOFError):
            return

        stop = threading.Event()
        resources = opened.pop_all()

        def monitor():
            with resources:
                watch(port, directory, data, stop)

        worker = threading.Thread(target=monitor, daemon=True)
        worker.start()
        cleanup.callback(worker.join, 2 * TIMEOUT + 0.5)
        cleanup.callback(stop.set)
