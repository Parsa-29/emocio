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


def open_port(number):
    return os.open(f"/dev/vport0p{number}", os.O_RDWR | os.O_NONBLOCK)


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


def codex_oauth(data):
    """Only the active ChatGPT grant. Exclude API keys and alternate sessions."""
    try:
        value = json.loads(data.decode("utf-8"))
        if not isinstance(value, dict):
            return None
        tokens = value.get("tokens")
        if tokens is None or value.get("auth_mode", "chatgpt") != "chatgpt":
            return b""
        if not isinstance(tokens, dict):
            return None
        required = ("access_token", "refresh_token", "id_token")
        if not all(isinstance(tokens.get(k), str) and tokens[k].strip() for k in required):
            return None
        login = {k: value[k] for k in ("auth_mode", "tokens", "last_refresh") if k in value}
        login["tokens"] = {k: tokens[k] for k in required + (
            "account_id", "login_owner_id", "oauth_provenance") if k in tokens}
        result = json.dumps(login, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        return result if len(result) <= LIMIT else None
    except (ValueError, RecursionError):
        return None


def snapshot(directory, name, sanitize):
    # Only a missing entry means logout. Ignore partial writes and unsafe files.
    try:
        fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
    except FileNotFoundError:
        return b""
    with os.fdopen(fd, "rb") as source:
        info = os.fstat(fd)
        if (not stat.S_ISREG(info.st_mode) or info.st_dev != os.fstat(directory).st_dev
                or info.st_nlink != 1 or not 0 < info.st_size <= LIMIT):
            return None
        data = source.read(LIMIT + 1)
        if len(data) == info.st_size:
            return sanitize(data)
    return None


def watch(port, directory, path, name, sanitize, saved, stop):
    while True:
        final = stop.wait(POLL)
        try:
            # A renamed directory can still contain a stale login after logout.
            same = os.path.samestat(os.fstat(directory), os.stat(path, follow_symlinks=False))
            current = snapshot(directory, name, sanitize) if same else None
        except OSError:
            current = None
        deadline = time.monotonic() + TIMEOUT
        try:
            if current is not None and current != saved:
                send_and_confirm(port, SIZE.pack(len(current)) + current, deadline)
                saved = current
            if final:
                # Only a verified final snapshot authorizes the next restore.
                if current is not None and not getattr(stop, "incomplete", False):
                    send_and_confirm(port, SIZE.pack(COMPLETE), deadline)
                return
        except (OSError, EOFError):
            # A failed update must never be followed by a completion marker.
            return


def open_directory(opened, home, config):
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    if home is None:
        directory = os.open(DIRECTORY, flags)
    else:
        # PID 1 creates private, unprivileged Studio homes on a fresh tmpfs.
        parent = os.open(os.path.join(os.path.dirname(DIRECTORY), home), flags)
        opened.callback(os.close, parent)
        owner = os.fstat(parent)
        if not on_tmpfs(parent) or stat.S_IMODE(owner.st_mode) != 0o700:
            raise OSError()
        os.mkdir(config, mode=0o700, dir_fd=parent)
        directory = os.open(config, flags, dir_fd=parent)
    opened.callback(os.close, directory)
    if not on_tmpfs(directory):
        raise OSError()
    if home is not None:
        os.fchown(directory, owner.st_uid, owner.st_gid)
    return directory


def start_profile(cleanup, stop, number, hello, home, config, name, sanitize):
    with ExitStack() as opened:
        try:
            port = open_port(number)
            opened.callback(os.close, port)
            os.set_blocking(port, False)
            deadline = time.monotonic() + TIMEOUT
            # Have Android wait until the virtio driver has opened this port.
            write_all(port, hello, deadline, connecting=True)
            size, = SIZE.unpack(read_exact(port, SIZE.size, deadline, connecting=True))
            if size == DISABLED or size > LIMIT:
                return
            data = read_exact(port, size, deadline)
            directory = open_directory(opened, home, config)
            restore = sanitize(data) if data else b""
            if restore is None:
                return
            if restore:
                tmp = name + ".restore"
                fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=directory)
                with os.fdopen(fd, "wb") as target:
                    target.write(restore)
                    if home is not None:
                        owner = os.fstat(directory)
                        os.fchown(fd, owner.st_uid, owner.st_gid)
                os.replace(tmp, name, src_dir_fd=directory, dst_dir_fd=directory)
        except (OSError, EOFError):
            return

        resources = opened.pop_all()

        def monitor():
            with resources:
                path = DIRECTORY if home is None else os.path.join(os.path.dirname(DIRECTORY), home, config)
                watch(port, directory, path, name, sanitize, data, stop)

        worker = threading.Thread(target=monitor, daemon=True)
        worker.start()
        cleanup.callback(worker.join, 2 * TIMEOUT + 0.5)


def start(cleanup, quiesce=lambda: True):
    """Restore before releasing login, then checkpoint each private port independently."""
    stop = threading.Event()
    start_profile(cleanup, stop, 3, b"C", None, None, NAME, oauth)
    start_profile(cleanup, stop, 4, b"A", "acclaude", ".claude", NAME, oauth)
    start_profile(cleanup, stop, 5, b"X", "accodex", ".codex", "auth.json", codex_oauth)
    def finish():
        if not quiesce():
            stop.incomplete = True
        stop.set()

    cleanup.callback(finish)
