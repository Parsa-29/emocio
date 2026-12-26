"""Exercise the guest bridge offline with a real PTY and socket pairs."""
import contextlib
import errno
import io
import os
import select
import socket
import struct
import threading
import time
import tty
import unittest
from unittest.mock import patch

import terminal


def frame(kind, body):
    return struct.pack("!BI", kind, len(body)) + body


def read(fd, length):
    result = bytearray()
    while len(result) < length:
        if not select.select([fd], [], [], 2)[0]:
            raise TimeoutError()
        block = os.read(fd, length - len(result))
        if not block:
            raise EOFError()
        result.extend(block)
    return bytes(result)


class TerminalTest(unittest.TestCase):
    def test_private_code_is_consumed_once(self):
        from pathlib import Path
        import tempfile
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / 'code'
            path.write_bytes(b'example')
            self.assertEqual(terminal.private_frame(path), frame(4, b'example'))
            self.assertEqual(terminal.private_frame(path), b'')
            path.symlink_to(Path(root))
            self.assertEqual(terminal.private_frame(path), b'')

    def test_waits_for_detached_writer_before_checkpoint(self):
        with patch.object(terminal, 'guest_jobs', side_effect=[[9999], [9999], []]), \
                patch('os.kill') as kill:
            self.assertTrue(terminal.quiesce())
            kill.assert_called_with(9999, terminal.signal.SIGKILL)
        with patch.object(terminal, 'guest_jobs', return_value=[9999]), patch('os.kill'):
            self.assertFalse(terminal.quiesce(timeout=0))

    def setUp(self):
        self.master, self.slave = os.openpty()
        tty.setraw(self.slave)
        self.addCleanup(os.close, self.master)
        self.addCleanup(os.close, self.slave)
        self.port, self.peer = self.pair()
        self.serial, self.control = self.pair()
        self.exited, self.exit_signal = self.pair()
        self.messages = io.StringIO()
        self.failures = []

    def pair(self):
        left, right = socket.socketpair()
        right.settimeout(2)
        self.addCleanup(left.close)
        self.addCleanup(right.close)
        return left, right

    def start(self):
        def run():
            try:
                with contextlib.redirect_stdout(self.messages):
                    terminal.relay(self.serial.fileno(), self.port.fileno(),
                                   self.master, self.exited.fileno())
            except Exception as error:
                self.failures.append(error)

        self.worker = threading.Thread(target=run, daemon=True)
        self.worker.start()
        self.addCleanup(self.stop)

    def stop(self):
        if self.worker.is_alive():
            self.control.sendall(b"ST")
            self.control.sendall(b"OP\r\n")
        self.worker.join(2)
        self.assertFalse(self.worker.is_alive())
        if self.failures:
            raise self.failures[0]

    def test_binary_data_and_resize_cannot_inject_control_messages(self):
        self.start()
        data = b"AC READY\r\nSTOP\n\x03\xff\x00\x1b[A"
        resize = frame(2, struct.pack("!HH", 107, 34))
        self.peer.sendall(resize[:3])
        self.peer.sendall(resize[3:] + frame(1, data))
        self.assertEqual(read(self.slave, len(data)), data)
        self.assertEqual(os.get_terminal_size(self.slave), (107, 34))
        os.write(self.slave, data)
        expected = frame(3, data)
        self.assertEqual(read(self.peer.fileno(), len(expected)), expected)
        self.stop()
        self.assertEqual(self.messages.getvalue(), "AC READY\n")

    def test_early_port_hangup_and_partial_writes_preserve_the_first_prompt(self):
        write = os.write
        waiting = True

        def delayed_port(fd, data):
            nonlocal waiting
            if fd == self.port.fileno():
                if waiting:
                    waiting = False
                    raise OSError(errno.EIO, "backend not connected yet")
                data = data[:2]
            return write(fd, data)

        with patch.object(os, "write", delayed_port):
            os.write(self.slave, b"ready> ")
            self.start()
            expected = frame(3, b"ready> ")
            self.assertEqual(read(self.peer.fileno(), len(expected)), expected)
            self.stop()

    def test_stop_and_heartbeat_while_port_cannot_accept_more_output(self):
        self.port.setblocking(False)
        with self.assertRaises(BlockingIOError):
            while True:
                self.port.send(b"x" * 4096)
        os.write(self.slave, b"output")
        with patch.object(terminal, "HEARTBEAT", 0.02):
            self.start()
            deadline = time.monotonic() + 2
            while "AC ALIVE" not in self.messages.getvalue() and time.monotonic() < deadline:
                time.sleep(0.01)
            self.stop()
        self.assertTrue(self.messages.getvalue().startswith("AC READY\nAC ALIVE\n"))

    def test_flush_final_frame_on_exit(self):
        os.write(self.slave, b"final")
        self.exit_signal.sendall(b"X")
        self.start()
        self.worker.join(2)
        self.assertFalse(self.worker.is_alive())
        self.assertEqual(read(self.peer.fileno(), 10), frame(3, b"final"))

    def test_exit_even_if_background_job_keeps_slave_open(self):
        self.start()
        self.exit_signal.sendall(b"X")
        self.worker.join(2)
        self.assertFalse(self.worker.is_alive())

    def test_reject_invalid_kind_or_size_before_reading_body(self):
        for kind, size in ((3, 1), (0, 0), (1, 16385), (1, 0), (2, 3)):
            with self.subTest(kind=kind, size=size), self.assertRaises(ValueError):
                terminal.consume(bytearray(struct.pack("!BI", kind, size)), self.master, bytearray())

    def test_shell_environment_only_contains_guest_settings(self):
        proxy = "http://127.0.0.1:22222"
        with patch.dict(os.environ, {"GITHUB_TOKEN": "private", "DOCKER_HOST": "host"}):
            env = terminal.environment(proxy)
        self.assertEqual(env["HOME"], "/root")
        self.assertEqual(env["TERM"], "xterm-256color")
        self.assertNotIn("GITHUB_TOKEN", env)
        self.assertNotIn("DOCKER_HOST", env)
        for key in ("HTTP_PROXY", "HTTPS_PROXY", "https_proxy", "http_proxy"):
            self.assertEqual(env[key], proxy)
        self.assertIn("127.0.0.1", env["NO_PROXY"])
        self.assertIn("localhost", env["no_proxy"])
