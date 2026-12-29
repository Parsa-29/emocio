"""Offline protocol checks. The socket pairs stand in for both sides of QEMU."""
import socket
import ssl
import struct
import threading
import unittest
from unittest.mock import patch

import tunnel


class GitHostsTest(unittest.TestCase):
    def test_github_endpoints(self):
        self.assertTrue({b"github.com:443", b"api.github.com:443"} <= tunnel.ALLOWED)
        self.assertFalse({b"github.com:80", b"github.com.example:443"} & tunnel.ALLOWED)


def read(sock, count):
    data = bytearray()
    while len(data) < count:
        part = sock.recv(count - len(data))
        if not part:
            raise EOFError()
        data.extend(part)
    return bytes(data)


def frame(kind, stream, body=b""):
    return struct.pack("!BIH", kind, stream, len(body)) + body


class TunnelTest(unittest.TestCase):
    def setUp(self):
        port, self.peer = self.pair()
        self.proxy = tunnel.Proxy(port.fileno())
        self.reader = threading.Thread(target=self.proxy.receive, daemon=True)
        self.reader.start()
        self.addCleanup(self.stop)

    def pair(self):
        a, b = socket.socketpair()
        b.settimeout(2)
        self.addCleanup(a.close)
        self.addCleanup(b.close)
        return a, b

    def stop(self):
        if self.reader.is_alive():
            self.peer.shutdown(socket.SHUT_RDWR)
        self.reader.join(2)
        self.assertFalse(self.reader.is_alive())

    def request(self, line):
        local, client = self.pair()
        self.proxy.accept(local)
        client.sendall(line + b"\r\nHost: ignored\r\n\r\n")
        return client

    def open(self, host):
        client = self.request(b"CONNECT " + host + b" HTTP/1.1")
        kind, stream, length = struct.unpack("!BIH", read(self.peer, 7))
        self.assertEqual((kind, read(self.peer, length)), (1, host))
        ack = frame(2, stream)
        self.peer.sendall(ack[:3])
        self.peer.sendall(ack[3:])
        self.assertIn(b"200", client.recv(256))
        return client, stream

    def test_streams_are_independent_and_binary_safe(self):
        a, first = self.open(b"chatgpt.com:443")
        b, second = self.open(b"auth.openai.com:443")
        self.assertNotEqual(first, second)
        b.sendall(b"\x00\r\n")
        self.assertEqual(read(self.peer, 10), frame(3, second, b"\x00\r\n"))
        self.peer.sendall(frame(3, first, b"\xff") + frame(4, second))
        self.assertEqual(read(a, 1), b"\xff")
        self.assertEqual(b.recv(1), b"")
        a.shutdown(socket.SHUT_RDWR)
        self.assertEqual(read(self.peer, 7), frame(4, first))

    def slow_reader(self):
        local, client = self.pair()
        local.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 8192)
        client.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8192)
        self.proxy.accept(local)
        client.sendall(b"CONNECT chatgpt.com:443 HTTP/1.1\r\n\r\n")
        _, stream, size = struct.unpack("!BIH", read(self.peer, 7))
        read(self.peer, size)
        self.peer.sendall(frame(2, stream))
        self.assertIn(b"200", client.recv(256))
        return client, stream

    def test_slow_reader_does_not_hold_up_another_stream(self):
        slow, first = self.slow_reader()
        fast, second = self.open(b"api.openai.com:443")
        try:
            for _ in range(5):
                self.peer.sendall(frame(3, first, b"x" * tunnel.LIMIT))
            self.peer.sendall(frame(3, second, b"ok"))
            self.assertEqual(read(fast, 2), b"ok")
        finally:
            slow.close()

    def test_setup_paused_reader_resumes_without_truncating_package(self):
        self.proxy.installing = True
        client, stream = self.slow_reader()
        blocks = [bytes([i]) * tunnel.LIMIT for i in range(96)]
        with self.proxy.lock:
            downstream = self.proxy.clients[stream]
        with downstream.changed:
            sender = threading.Thread(target=self.peer.sendall, args=(
                b"".join(frame(3, stream, b) for b in blocks) + frame(4, stream),))
            sender.start()
            self.assertTrue(downstream.changed.wait_for(
                lambda: downstream.closed or len(downstream.pending) == 16 * tunnel.LIMIT, 2))
        self.assertEqual(read(client, len(blocks) * tunnel.LIMIT), b"".join(blocks))
        self.assertEqual(client.recv(1), b"")
        sender.join(2)
        self.assertFalse(sender.is_alive())

    def test_setup_disconnect_releases_blocked_producer(self):
        local, _ = self.pair()
        downstream = tunnel.Downstream(local)
        self.assertTrue(downstream.enqueue(b"x" * (16 * tunnel.LIMIT)))
        waiting = threading.Event()
        wait = downstream.changed.wait

        def observed_wait(timeout):
            waiting.set()
            return wait(timeout)

        accepted = []
        with patch.object(downstream.changed, "wait", observed_wait):
            sender = threading.Thread(target=lambda: accepted.append(
                downstream.enqueue(b"y", installing=True)))
            sender.start()
            try:
                self.assertTrue(waiting.wait(1))
            finally:
                downstream.abort()
                sender.join(1)
        self.assertFalse(sender.is_alive())
        self.assertEqual(accepted, [False])

    def test_setup_mode_ends_even_if_installer_raises(self):
        def fail(url):
            self.assertTrue(self.proxy.installing)
            self.assertTrue(url.startswith("http://127.0.0.1:"))
            raise RuntimeError("setup interrupted")

        with patch("tunnel.os.open"), patch("tunnel.Proxy", return_value=self.proxy), \
                patch("tunnel.threading.Thread"), socket.socket() as listener, \
                patch("tunnel.socket.socket", return_value=listener):
            with self.assertRaisesRegex(RuntimeError, "setup interrupted"):
                tunnel.start(setup=fail)
        self.assertFalse(self.proxy.installing)

    def test_slow_reader_overflow_only_closes_its_own_stream(self):
        slow, first = self.slow_reader()
        fast, second = self.open(b"api.openai.com:443")
        try:
            for _ in range(64):
                self.peer.sendall(frame(3, first, b"x" * tunnel.LIMIT))
            self.assertEqual(read(self.peer, 7), frame(4, first))
            self.peer.sendall(frame(3, second, b"ok"))
            self.assertEqual(read(fast, 2), b"ok")
        finally:
            slow.close()

    def test_close_drains_buffered_data_in_order(self):
        client, stream = self.open(b"chatgpt.com:443")
        pieces = [bytes([i]) * 1024 for i in range(70)]
        self.peer.sendall(b"".join(frame(3, stream, b) for b in pieces) + frame(4, stream))
        self.assertEqual(read(client, 70 * 1024), b"".join(pieces))
        self.assertEqual(client.recv(1), b"")

    def test_never_accepts_non_connect_or_other_authorities(self):
        for line in (b"GET / HTTP/1.1", b"CONNECT chatgpt.com:80 HTTP/1.1",
                     b"CONNECT chatgpt.com.evil:443 HTTP/1.1",
                     b"CONNECT 10.0.2.2:443 HTTP/1.0"):
            self.assertIn(b"403", self.request(line).recv(256))
        self.open(b"api.openai.com:443")

    def test_header_limit_without_terminator(self):
        local, client = self.pair()
        self.proxy.accept(local)
        client.sendall(b"x" * 8192)
        self.assertIn(b"403", client.recv(256))

    def test_bounded_concurrency_includes_incomplete_requests(self):
        for _ in range(8):
            local, _client = self.pair()
            self.proxy.accept(local)
        local, ninth = self.pair()
        self.proxy.accept(local)
        self.assertEqual(ninth.recv(1), b"")

    def test_failed_dial_does_not_report_success(self):
        client = self.request(b"CONNECT chatgpt.com:443 HTTP/1.1")
        _, stream, length = struct.unpack("!BIH", read(self.peer, 7))
        read(self.peer, length)
        self.peer.sendall(frame(4, stream))
        self.assertIn(b"502", client.recv(256))

    def test_transport_shutdown_rejects_late_writes(self):
        self.peer.shutdown(socket.SHUT_WR)
        self.reader.join(2)
        self.assertFalse(self.reader.is_alive())
        with self.assertRaises(EOFError):
            self.proxy.send(tunnel.CLOSE, 1)

    def test_oversize_frame_fails_closed(self):
        client, stream = self.open(b"auth0.openai.com:443")
        self.peer.sendall(struct.pack("!BIH", 3, stream, 65535))
        self.assertEqual(client.recv(1), b"")

    @patch("tunnel.HTTPSConnection")
    def test_probe_requires_trusted_tls_via_loopback(self, connection):
        proxy = "http://127.0.0.1:9010"
        self.assertFalse(tunnel.probe("http://10.0.2.2:9010"))
        connection.assert_not_called()
        self.assertTrue(tunnel.probe(proxy))
        self.assertEqual(connection.call_args.args, ("127.0.0.1", 9010))
        context = connection.call_args.kwargs["context"]
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
        connection.return_value.set_tunnel.assert_called_once_with("auth.openai.com", 443)
        connection.return_value.connect.side_effect = ssl.SSLError()
        self.assertFalse(tunnel.probe(proxy))
