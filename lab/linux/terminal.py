"""Interactive PTY for the dedicated terminal VM. Never print terminal data."""
from contextlib import ExitStack, suppress
import base64
import hashlib
import json
from pathlib import Path
import tempfile
import errno
import os
import select
import signal
import socket
import struct
import subprocess
import termios
import time
import tty

import claude_sync
import project_sync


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


class Inbox:
    """Single, bounded text snapshot in terminal tmpfs. Never paste data into the PTY."""
    def __init__(self, root):
        self.root = root
        self.data = bytearray()
        self.identity = None

    def chunk(self, packet):
        try:
            if not 40 < len(packet) <= 12040:
                raise ValueError()
            digest, total, offset = struct.unpack("!32sII", packet[:40])
            block = packet[40:]
            if not 0 < total <= project_sync.UPLOAD_WIRE or (offset != 0xffffffff and offset + len(block) > total):
                raise ValueError()
            if (self.root / 'incoming').exists():
                return b"Upload pending. Review or discard it first."
            if offset == 0xffffffff:
                # Repair probe. Trust only complete blocks matching the selected folder.
                # Retain the old repair format up to 375 packet hashes. Above that
                # group four packets so even the largest probe fits one frame.
                group = 12000 if total <= 375 * 12000 else 48000
                if len(block) != 32 * ((total + group - 1) // group):
                    raise ValueError()
                resume = 0
                if self.identity == (digest, total):
                    for i in range(0, len(block), 32):
                        chunk = self.data[resume:resume + group]
                        if len(chunk) != group or hashlib.sha256(chunk).digest() != block[i:i+32]:
                            break
                        resume += group
                del self.data[resume:]
                return f"\x1b]7718;{digest.hex()};{resume}\x07".encode()
            if offset == 0 and self.identity != (digest, total):
                self.data.clear()
                self.identity = (digest, total)
            if self.identity != (digest, total) or offset > len(self.data):
                raise ValueError()
            if offset == len(self.data):
                self.data.extend(block)
            elif self.data[offset:offset + len(block)] != block:
                raise ValueError()
            if len(self.data) != total:
                return b""
            if hashlib.sha256(self.data).digest() != digest:
                return b"Upload rejected. Reselect the folder and choose Resume to repair it."
            # Only a list of string pairs is valid. Bound container expansion
            # before parsing an untrusted large payload, even with a valid digest.
            if (self.data.count(b'[') > project_sync.UPLOAD_FILES + 1 or b'{' in self.data
                    or self.data.count(b',') >= project_sync.UPLOAD_FILES * 2):
                raise ValueError()
            count = self.stage(json.loads(self.data.decode("utf-8")))
            self.data.clear()
            self.identity = None
            return f"Ready: {count} files. SHA-256 {digest.hex()}. Review with emocio inbox, then emocio receive NAME.".encode()
        except (ValueError, OSError, RecursionError):
            self.identity = None
            self.data.clear()
            return b"Upload rejected. Check paths, size, contents and digest."

    def stage(self, files):
        if not isinstance(files, list) or not 1 <= len(files) <= project_sync.UPLOAD_FILES:
            raise ValueError()
        size, seen = 0, {}
        with tempfile.TemporaryDirectory(dir=self.root) as stage:
            for entry in files:
                if not isinstance(entry, list) or len(entry) != 2 or not all(isinstance(s,str) for s in entry):
                    raise ValueError()
                path, encoded = entry
                project_sync.validate(path, None)
                for parent in Path(path).parents:
                    if seen.setdefault(str(parent).lower(), parent) != parent:
                        raise ValueError()
                if path.lower() in seen or len(encoded) > 4 * ((project_sync.UPLOAD_FILE_BYTES + 2) // 3):
                    raise ValueError()
                seen[path.lower()] = None
                raw = base64.b64decode(encoded, validate=True)
                size += len(raw)
                if size > project_sync.UPLOAD_BYTES or len(raw) > project_sync.UPLOAD_FILE_BYTES or b'\0' in raw or b'PRIVATE KEY-----' in raw:
                    raise ValueError()
                project_sync.validate(path, raw)
                dest = Path(stage) / path
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open("xb") as stream:
                    stream.write(raw)
            os.rename(stage, self.root / 'incoming')
        return len(files)


def attach_jobs(pid, root=Path('/sys/fs/cgroup')):
    """Move the blocked shell before login. Keep the serial bridge and PID 1 unrestricted."""
    try:
        if 'cpu' not in (root / 'cgroup.controllers').read_text().split():
            return None
        (root / 'cgroup.subtree_control').write_text('+cpu\n')
        jobs = root / 'emocio-jobs'
        jobs.mkdir()
        members = jobs / 'cgroup.procs'
        members.write_text(f'{pid}\n')
        if str(pid) in members.read_text().split():
            return jobs
    except OSError:
        pass
    return None


def set_power(jobs, line):
    """Only typed lifecycle messages may change this guest's aggregate workload budget."""
    budget = {b'POWER 0': 'max', b'POWER 1': '70000', b'POWER 2': '35000'}.get(line)
    if budget is None:
        return None
    if jobs is not None:
        try:
            limit = jobs / 'cpu.max'
            value = budget + ' 100000'
            limit.write_text(value + '\n')
            if limit.read_text().strip() == value:
                return chr(line[-1])
        except OSError:
            pass
    return 'unavailable'


def desk_request(data, proxy, jobs=None):
    # The first 16 bytes are an Android-generated reply route, never shell text.
    import re
    try:
        request = data[16:]
        if not re.fullmatch(rb'[A-Za-z0-9_-]{1,4096}', request):
            raise ValueError()
        env = environment(proxy)
        env['PATH'] = '/run/emocio:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin'
        args = ['/bin/busybox', 'chroot', '/workspace', '/run/emocio/python3',
                '-I', '-S', '-B', '/run/emocio/desk.py', '--stdin']
        if jobs is not None:
            # Join before exec. The static wrapper sees no request data in its arguments.
            args = ['/bin/busybox', 'sh', '-c', 'echo $$ > "$0" || exit 1; exec "$@"',
                    str(jobs / 'cgroup.procs'), *args]
        result = subprocess.run(args,
            env=env,input=request,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=35)
        encoded = result.stdout.strip()
        if result.returncode or not re.fullmatch(rb'EMOCIO-DESK:[A-Za-z0-9_-]{1,16360}',encoded):
            raise ValueError()
        return data[:16] + encoded.split(b':',1)[1]
    except (OSError, ValueError, subprocess.TimeoutExpired):
        return data[:16] + b'!'


def consume(buffer, master, pending, inbox=None, replies=None, workspace=None):
    while len(buffer) >= HEADER.size:
        kind, length = HEADER.unpack_from(buffer)
        if not ((kind == INPUT and 0 < length <= LIMIT) or (kind == RESIZE and length == 4)
                or (workspace and ((kind == 8 and 16 < length <= 4112) or (kind == 9 and 1 < length <= 8192)))
                or (kind == 6 and inbox is not None and 40 < length <= 12040)):
            raise ValueError("invalid terminal frame")
        end = HEADER.size + length
        if len(buffer) < end:
            return
        if kind in (8,9):
            workspace(kind, bytes(buffer[HEADER.size:end]))
        elif kind == 6:
            message = inbox.chunk(bytes(buffer[HEADER.size:end]))
            if message and len(replies) < LIMIT:
                payload = b"\r\n" + message + b"\r\n"
                replies.extend(HEADER.pack(OUTPUT, len(payload)) + payload)
        elif kind == INPUT:
            pending.extend(buffer[HEADER.size:end])
        else:
            cols, rows = struct.unpack_from("!HH", buffer, HEADER.size)
            if cols and rows:
                termios.tcsetwinsize(master, (rows, cols))
        del buffer[:end]


def private_frame(path=Path('/workspace/run/accodex/.pair-ready')):
    """Consume a private tmpfs result once. Never inject into the PTY."""
    import stat
    try:
        with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), 'rb') as stream:
            path.unlink()
            info = os.fstat(stream.fileno())
            if stat.S_ISREG(info.st_mode) and info.st_nlink == 0 and 0 < info.st_size <= LIMIT:
                data = stream.read(LIMIT + 1)
                if len(data) == info.st_size:
                    return HEADER.pack(4, len(data)) + data
    except OSError:
        pass
    return b''


def guest_jobs():
    jobs = []
    for item in os.listdir('/proc'):
        if item.isdigit() and int(item) > 1:
            with suppress(ProcessLookupError, FileNotFoundError):
                if os.path.samefile('/proc/' + item + '/root', '/workspace'):
                    jobs.append(int(item))
    return jobs


def quiesce(timeout=1.0):
    """Stop detached chroot jobs and confirm exit before authorizing restore."""
    deadline = time.monotonic() + timeout
    try:
        while jobs := guest_jobs():
            for pid in jobs:
                with suppress(ProcessLookupError):
                    os.kill(pid, signal.SIGKILL)
            if time.monotonic() >= deadline:
                return False
            time.sleep(0.02)
        return True
    except OSError:
        return False


def next_probe(now, active, heartbeat):
    """After a quiet minute, piggyback on the existing liveness check."""
    return heartbeat if now - active >= 60 else now + 5


def agent_snapshot(root):
    """Only non-secret metadata. A local session file or transport lease does not imply online access."""
    import fcntl
    import stat

    def regular(path):
        try:
            info = path.lstat()
            return stat.S_ISREG(info.st_mode) and info.st_size > 0
        except OSError:
            return False

    def metadata(agent, login, binaries):
        home = root / 'run' / ('ac' + agent)
        installed = any(os.access(root / binary, os.X_OK) and (root / binary).is_file() for binary in binaries)
        credentials = False
        remote = 0
        try:
            fd = os.open(home, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                credentials = not (home / login).parent.is_symlink() and regular(home / login)
                try:
                    # A shared probe cannot seize the exclusive lease from a running agent.
                    fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
                    if agent == 'codex' and (home / '.managed').is_file():
                        remote = 2
                except BlockingIOError:
                    remote = 1
            finally:
                os.close(fd)
        except OSError:
            return '---'
        return f'{int(installed)}{int(credentials)}{remote}'

    codex = metadata('codex', '.codex/auth.json', ('run/emocio/codex',))
    claude = metadata('claude', '.claude/.credentials.json', ('usr/bin/claude', 'usr/local/bin/claude'))
    return f'AC AGENTS {codex} {claude}'


class GuestLoad:
    """Expose only aggregate CPU and two process-presence flags, never arguments."""
    def __init__(self, root=Path('/proc')):
        self.root = root
        self.last = None

    def sample(self):
        try:
            with (self.root / 'stat').open('rb') as info:
                counters = list(map(int, info.readline(512).split()[1:9]))
            total, idle = sum(counters), counters[3] + counters[4]
            previous, self.last = self.last, (total, idle)
            if previous is None or total <= previous[0]:
                return None
            elapsed = total - previous[0]
            busy = elapsed - (idle - previous[1])
            if not 0 <= busy <= elapsed:
                return None
            agents = 0
            for pid in self.root.iterdir():
                if pid.name.isdigit():
                    with suppress(OSError):
                        name = (pid / 'comm').read_bytes().strip()
                        agents |= {b'claude': 1, b'codex': 2}.get(name, 0)
            return f'EMOCIO_PERF {round(100 * busy / elapsed)} {agents}'
        except (OSError, IndexError, ValueError):
            self.last = None
            return None


def relay(serial, port, master, exited, dashboard=False, workspace=False, proxy=None, jobs=None):
    for fd in (serial, port, master):
        os.set_blocking(fd, False)
    inbox = Inbox(Path("/workspace/run"))
    control = b""
    buffer, to_shell, to_android = bytearray(), bytearray(), bytearray()
    task = None
    def dispatch(kind, payload):
        nonlocal task
        if kind == 9:
            import project_env
            try:
                project_env.change(Path('/workspace/run/project-env'), payload)
                result = 1
            except (ValueError, OSError):
                result = 0
            to_android.extend(HEADER.pack(9,1) + bytes([result]))
        elif task is None:
            task = pool.submit(desk_request, payload, proxy, jobs)
        else:
            to_android.extend(HEADER.pack(8,17) + payload[:16] + b'!')

    if workspace:
        from concurrent.futures import ThreadPoolExecutor
        pool = ThreadPoolExecutor(max_workers=1)
        to_android.extend(HEADER.pack(10, 1) + bytes([1]))
    connected = False
    retry = 0
    drain_until = None
    print("AC READY", flush=True)
    next_sample, previous = 0, None
    active = time.monotonic()
    load = GuestLoad()
    load.sample()
    heartbeat = time.monotonic() + HEARTBEAT
    while True:
        now = time.monotonic()
        if now >= heartbeat:
            print("AC ALIVE", flush=True)
            heartbeat = now + HEARTBEAT
            sample = load.sample()
            if sample:
                print(sample, flush=True)

        # At most one output frame and a bounded input queue. Keep checking
        # serial and the shell pidfd even while either side is backpressured.
        reads, writes = [serial], []
        deadline = heartbeat
        if task is not None:
            if task.done():
                answer = task.result()
                task = None
                to_android.extend(HEADER.pack(8,len(answer)) + answer)
            else:
                deadline = min(deadline,now+0.05)
        if dashboard:
            if now >= next_sample:
                current = agent_snapshot(Path('/workspace'))
                if current != previous:
                    print(current, flush=True)
                    previous = current
                    active = now
                next_sample = next_probe(now, active, heartbeat)
            deadline = min(deadline, next_sample)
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
            for line in lines[:-1]:
                result = set_power(jobs, line.removesuffix(b'\r'))
                if result is not None:
                    print("EMOCIO_POWER", result, flush=True)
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
                active = time.monotonic()
                next_sample = min(next_sample, active + 5)
                buffer.extend(chunk)
                consume(buffer, master, to_shell, inbox, to_android, dispatch if workspace else None)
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
                if b'\n' in chunk:
                    to_android.extend(private_frame())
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


def benchmark():
    """Measure a fixed synthetic workload outside the writable terminal disk."""
    def elapsed(start):
        return (time.monotonic_ns() - start + 999999) // 1000000

    start = time.monotonic_ns()
    subprocess.run(["git", "hash-object", "--stdin"], input=b"Emocio" * 4096,
                   cwd="/", env={"PATH": "/usr/bin:/bin", "GIT_CONFIG_NOSYSTEM": "1"},
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10, check=True)
    git_ms = elapsed(start)
    start = time.monotonic_ns()
    sum(i * i for i in range(20000))
    compute_ms = elapsed(start)
    master, slave = os.openpty()
    try:
        tty.setraw(slave)
        start = time.monotonic_ns()
        for source, dest in ((master, slave), (slave, master)):
            os.write(source, b"x")
            if not select.select([dest], [], [], 2)[0] or os.read(dest, 1) != b"x":
                raise RuntimeError("PTY probe failed")
        return git_ms, compute_ms, elapsed(start)
    finally:
        os.close(master)
        os.close(slave)


def setup_agents(proxy):
    """Only the explicit setup boot may fetch packages. Keep the PTY closed until done."""
    if "emocio.setup=1" not in Path("/proc/cmdline").read_text().split():
        return
    env = environment(proxy)
    env.update(CODEX_HOME="/run/codex", DISABLE_AUTOUPDATER="1", DISABLE_TELEMETRY="1")
    steps = (
        ("CODEX", 45, ["/run/emocio/codex", "--version"]),
        # The signed image supplies setup-claude, which ends with claude --version.
        ("CLAUDE", 600, ["/bin/sh", "-ec",
                         "if command -v claude >/dev/null && claude --version; then exit 0; fi; "
                         "exec /usr/local/bin/setup-claude"]),
    )
    for stage, timeout, args in steps:
        print("AC SETUP", stage, flush=True)
        deadline = time.monotonic() + timeout
        # Only the package stage may retry. Never replay interactive commands.
        attempts = 2 if stage == "CLAUDE" else 1
        try:
            for attempt in range(attempts):
                if attempt:
                    time.sleep(3)
                if time.monotonic() >= deadline:
                    print("AC SETUP FAILED", flush=True)
                    return
                with subprocess.Popen(["/bin/busybox", "chroot", "/workspace", *args],
                                      env=env, start_new_session=True, stdin=subprocess.DEVNULL,
                                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as job:
                    try:
                        if job.wait(timeout=max(0, deadline - time.monotonic())) == 0:
                            break
                    except subprocess.TimeoutExpired:
                        with suppress(ProcessLookupError):
                            os.killpg(job.pid, signal.SIGKILL)
                        raise
            else:
                print("AC SETUP FAILED", flush=True)
                return
        except (OSError, subprocess.TimeoutExpired):
            print("AC SETUP FAILED", flush=True)
            return
    print("AC SETUP OK", flush=True)


def run(serial, port):
    import tunnel
    with open("/proc/meminfo", encoding="ascii") as info:
        memory = next(int(row.split()[1]) for row in info if row.startswith("MemTotal:"))
    print("AC METRICS", memory, os.cpu_count(), *benchmark(), flush=True)
    parent, child = socket.socketpair()
    with parent, child, ExitStack() as cleanup:
        pid, master = os.forkpty()
        if pid == 0:
            parent.close()
            login(child)
        child.close()
        try:
            claude_sync.start(cleanup, quiesce)
            proxy = tunnel.start(setup=setup_agents)
            jobs = attach_jobs(pid)
            parent.sendall(proxy.encode("ascii") + b"\n")
            if parent.recv(1):
                raise RuntimeError("terminal login failed")
            exited = os.pidfd_open(pid)
            try:
                relay(serial, port, master, exited, proxy=proxy, jobs=jobs,
                      workspace="emocio.workspace=1" in Path("/proc/cmdline").read_text().split(),
                      dashboard="emocio.dashboard=1" in Path("/proc/cmdline").read_text().split())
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
