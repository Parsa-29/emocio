"""Guest-only CONNECT proxy. Android independently checks every destination."""
from contextlib import suppress
from http.client import HTTPSConnection, HTTPException
import os
from pathlib import Path
import re
import socket
import ssl
import struct
import threading


# Each frame is a kind, positive stream ID and byte count, all in network order.
HEADER = struct.Struct("!BIH")
OPEN, READY, DATA, CLOSE = 1, 2, 3, 4
LIMIT = 16384
ALLOWED = {b"auth.openai.com:443", b"chatgpt.com:443", b"api.openai.com:443",
           b"auth0.openai.com:443", b"api.github.com:443", b"github.com:443"}


TERMINAL = {b"auth.openai.com:443", b"chatgpt.com:443", b"auth0.openai.com:443",
            b"dl-cdn.alpinelinux.org:443",
            b"downloads.claude.ai:443",
            b"api.anthropic.com:443",
            b"claude.ai:443",
            b"platform.claude.com:443",
            b"console.anthropic.com:443",
            b"github.com:443",
            b"api.github.com:443",
            b"registry.npmjs.org:443",
            b"pypi.org:443",
            b"files.pythonhosted.org:443"}


def project_hosts(root):
    """Narrow new connections for the active shell. No policy can add a host."""
    try:
        active = root / '.active'
        if not active.exists():
            return TERMINAL
        name = active.read_bytes().rstrip(b'\n')
        if not re.fullmatch(rb'[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}', name):
            return set()
        path = root / '.network' / name.decode('ascii')
        if path.is_symlink():
            return set()
        if not path.exists():
            return TERMINAL
        with path.open('rb') as stream:
            data = stream.read(1025)
        hosts = set(data.splitlines())
        return hosts if len(data) <= 1024 and hosts <= TERMINAL else set()
    except OSError:
        return set()


def connect_request(sock):
    header = bytearray()
    while len(header) < 8192:
        block = sock.recv(8192 - len(header))
        if not block:
            break
        header.extend(block)
        if b"\r\n\r\n" in header:
            head, _, pending = header.partition(b"\r\n\r\n")
            parts = bytes(head).split(b"\r\n", 1)[0].split(b" ")
            if (len(parts) == 3 and parts[0] == b"CONNECT" and parts[1] in ALLOWED
                    and (ALLOWED is not TERMINAL or parts[1] in project_hosts(Path("/workspace/projects")))
                    and parts[2] in (b"HTTP/1.0", b"HTTP/1.1")):
                return parts[1], pending
            break
    return None, None


class Downstream:
    """Bound memory per stream and isolate slow interactive clients."""

    def __init__(self, sock):
        self.sock = sock
        self.ready = threading.Event()
        self.changed = threading.Condition()
        self.pending = bytearray()
        self.closed = False
        self.worker = threading.Thread(target=self.drain, daemon=True)

    def enqueue(self, body, *, installing=False):
        with self.changed:
            # Only the pre-shell installer owns the tunnel exclusively. Let TCP
            # slow down while apk unpacks a burst instead of truncating TLS.
            if installing:
                self.changed.wait_for(
                    lambda: self.closed or len(self.pending) + len(body) <= 16 * LIMIT,
                    timeout=10)
            if self.closed or len(self.pending) + len(body) > 16 * LIMIT:
                return False
            self.pending.extend(body)
            self.changed.notify()
            return True

    def finish(self):
        with self.changed:
            self.closed = True
            self.changed.notify_all()

    def abort(self):
        self.finish()
        with suppress(OSError):
            self.sock.shutdown(socket.SHUT_RDWR)
        self.ready.set()

    def drain(self):
        try:
            while True:
                with self.changed:
                    self.changed.wait_for(lambda: self.pending or self.closed)
                    if not self.pending:
                        return
                    chunk, self.pending = self.pending, bytearray()
                    self.changed.notify_all()
                self.sock.sendall(chunk)
        except OSError:
            pass
        finally:
            self.abort()


class Proxy:
    def __init__(self, fd):
        self.fd = fd
        self.writer = threading.Lock()
        self.lock = threading.Lock()
        self.slots = threading.BoundedSemaphore(8)
        self.clients = {}
        self.installing = False
        self.sequence = 0
        self.closed = False

    def send(self, kind, stream, body=b""):
        data = memoryview(HEADER.pack(kind, stream, len(body)) + body)
        with self.writer:
            if self.closed:
                raise EOFError()
            while data:
                size = os.write(self.fd, data)
                if not size:
                    raise EOFError()
                data = data[size:]

    def read(self, count):
        data = bytearray()
        while len(data) < count:
            block = os.read(self.fd, count - len(data))
            if not block:
                raise EOFError()
            data.extend(block)
        return bytes(data)

    def receive(self):
        try:
            while True:
                kind, stream, size = HEADER.unpack(self.read(HEADER.size))
                if not ((kind == DATA and 0 < size <= LIMIT)
                        or (kind in (READY, CLOSE) and size == 0)):
                    break
                body = self.read(size)
                with self.lock:
                    client = self.clients.get(stream)
                    if kind == CLOSE:
                        self.clients.pop(stream, None)
                if client is None:  # Late frame for a disconnected client.
                    continue
                try:
                    # Only the initial short HTTP response goes to an empty socket.
                    if kind == READY and not client.ready.is_set():
                        client.sock.sendall(b"HTTP/1.1 200 Connection established\r\n\r\n")
                        client.ready.set()
                    elif kind == DATA and client.ready.is_set():
                        if not client.enqueue(body, installing=self.installing):
                            client.abort()
                    elif kind == CLOSE:
                        if not client.ready.is_set():
                            client.sock.sendall(b"HTTP/1.1 502 Bad Gateway\r\n\r\n")
                        client.finish()
                    else:
                        break
                except OSError:
                    client.abort()
        except (EOFError, OSError):
            pass
        finally:
            with self.lock:
                self.closed = True
                for client in self.clients.values():
                    client.abort()
                self.clients.clear()

    def accept(self, sock):
        if self.closed or not self.slots.acquire(False):
            sock.close()
            return
        threading.Thread(target=self.forward, args=(sock,), daemon=True).start()

    def forward(self, sock):
        stream = client = None
        try:
            sock.settimeout(10)
            host, pending = connect_request(sock)
            if not host:
                sock.sendall(b"HTTP/1.1 403 Forbidden\r\n\r\n")
                return
            client = Downstream(sock)
            client.worker.start()
            with self.lock:
                if self.closed or self.sequence == 0x7fffffff:
                    return
                self.sequence += 1
                stream = self.sequence
                self.clients[stream] = client
            self.send(OPEN, stream, host)
            if not client.ready.wait(20):
                return
            with self.lock:
                if stream not in self.clients:
                    return
            if pending:
                self.send(DATA, stream, pending)
            while True:
                try:
                    data = sock.recv(LIMIT)
                except socket.timeout:
                    continue  # The server can still be streaming a response.
                if not data:
                    return
                self.send(DATA, stream, data)
        except (OSError, EOFError):
            pass
        finally:
            with self.lock:
                active = self.clients.pop(stream, None)
            if client is not None and client.worker.ident is not None:
                client.abort()
                client.worker.join()
            sock.close()
            if active:
                with suppress(OSError, EOFError):
                    self.send(CLOSE, stream)
            self.slots.release()

    def serve(self, listener):
        with listener:
            while not self.closed:
                client, _ = listener.accept()
                self.accept(client)


def start(*, setup=None):
    proxy = Proxy(os.open("/dev/vport0p1", os.O_RDWR))
    listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    listener.bind(("127.0.0.1", 0))
    listener.listen(8)
    url = f"http://127.0.0.1:{listener.getsockname()[1]}"
    threading.Thread(target=proxy.receive, daemon=True).start()
    threading.Thread(target=proxy.serve, args=(listener,), daemon=True).start()
    if setup is not None:
        proxy.installing = True
        try:
            setup(url)
        finally:
            proxy.installing = False
    return url


def probe(url):
    """Verify the TLS handshake and hostname without transmitting an account request."""
    match = re.fullmatch(r"http://127\.0\.0\.1:([0-9]{1,5})", url)
    if not match or not 0 < int(match[1]) < 65536:
        return False
    try:
        conn = HTTPSConnection("127.0.0.1", int(match[1]), timeout=15,
                               context=ssl.create_default_context())
        try:
            conn.set_tunnel("auth.openai.com", 443)
            conn.connect()
            return True
        finally:
            conn.close()
    except (OSError, HTTPException):
        return False
