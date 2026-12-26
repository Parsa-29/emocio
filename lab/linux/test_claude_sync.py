"""Offline terminal-only credential protocol with synthetic bytes and socket pairs."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack, redirect_stderr, redirect_stdout
import errno
import io
import os
from pathlib import Path
import select
import socket
import stat
import struct
from tempfile import TemporaryDirectory
import time
import unittest
from unittest.mock import patch

import claude_sync
import terminal

INITIAL = b'{"claudeAiOauth":{"accessToken":"synthetic"}}\n'
REFRESH = INITIAL.replace(b"synthetic", b"refreshed")


def frame(body):
    return struct.pack("!I", len(body)) + body


class ClaudeSyncTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(TemporaryDirectory()))
        self.directory = self.root / "claude"
        self.directory.mkdir(mode=0o700)
        self.path = self.directory / ".credentials.json"
        self.port, self.peer = socket.socketpair()
        stack.enter_context(self.port)
        stack.enter_context(self.peer)
        self.peer.settimeout(1)
        stack.enter_context(patch.object(claude_sync, "open_port", self.port.detach))
        stack.enter_context(patch.object(claude_sync, "DIRECTORY", str(self.directory)))
        dev = self.directory.stat().st_dev
        self.mounts = self.root / "mountinfo"
        self.mounts.write_text(f"2 1 {os.major(dev)}:{os.minor(dev)} / /workspace/run rw - tmpfs tmpfs rw\n")
        stack.enter_context(patch.object(claude_sync, "MOUNTINFO", str(self.mounts)))
        stack.enter_context(patch.object(claude_sync, "POLL", 0.01))
        stack.enter_context(patch.object(claude_sync, "TIMEOUT", 0.3))
        self.messages = io.StringIO()
        stack.enter_context(redirect_stdout(self.messages))
        stack.enter_context(redirect_stderr(self.messages))
        self.session = stack.enter_context(ExitStack())

    def start(self, data):
        def android():
            hello = self.peer.recv(1)
            if hello == b"C":
                self.peer.sendall(data)
            return hello

        with ThreadPoolExecutor(max_workers=1) as pool:
            reply = pool.submit(android)
            claude_sync.start(self.session)
            self.assertEqual(reply.result(), b"C")

    def receive(self, data):
        self.expect(frame(data))

    def expect(self, expected):
        received = bytearray()
        while len(received) < len(expected):
            part = self.peer.recv(len(expected) - len(received))
            self.assertTrue(part)
            received.extend(part)
        self.assertEqual(received, expected)

    def finish(self, last=None):
        with ThreadPoolExecutor(max_workers=1) as pool:
            closed = pool.submit(self.session.close)
            if last is not None:
                self.receive(last)
                self.quiet()
                self.peer.sendall(b"\x01")
            self.expect(struct.pack("!I", 0xfffffffe))
            self.quiet()
            self.peer.sendall(b"\x01")
            closed.result()
        self.assertEqual(self.peer.recv(1), b"")

    def quiet(self):
        self.assertFalse(select.select([self.peer], [], [], 0.05)[0])

    def test_restore_before_login_then_refresh_once_and_logout(self):
        self.assertEqual(terminal.environment("")["CLAUDE_CONFIG_DIR"], "/run/claude")
        self.start(frame(INITIAL))
        self.assertEqual(self.path.read_bytes(), INITIAL)
        self.assertEqual(stat.S_IMODE(self.path.stat().st_mode), 0o600)
        (self.directory / "other.json").write_bytes(REFRESH)
        self.quiet()
        self.path.write_bytes(REFRESH)
        self.receive(REFRESH)
        self.peer.sendall(b"\x01")
        self.quiet()
        self.path.unlink()
        self.receive(b"")
        self.peer.sendall(b"\x01")
        self.finish()
        self.assertEqual(self.messages.getvalue(), "")

    def test_disabled_closes_immediately(self):
        self.start(b"\xff" * 4)
        self.assertEqual(self.peer.recv(1), b"")
        self.assertFalse(self.path.exists())

    def test_stop_sends_last_change_even_before_first_poll(self):
        with patch.object(claude_sync, "POLL", 60):
            self.start(frame(b""))
            self.path.write_bytes(INITIAL)
            self.finish(INITIAL)

    def test_unchanged_session_still_confirms_clean_stop(self):
        self.start(frame(INITIAL))
        self.finish()

    def test_invalid_final_snapshot_never_confirms_stop(self):
        self.start(frame(INITIAL))
        self.path.write_bytes(b"{")
        self.session.close()
        self.assertEqual(self.peer.recv(1), b"")

    def test_read_error_never_confirms_stop(self):
        self.start(frame(INITIAL))
        self.path.unlink()
        self.path.symlink_to(self.root / "other")
        self.session.close()
        self.assertEqual(self.peer.recv(1), b"")

    def test_missing_or_empty_oauth_token_means_logout(self):
        self.start(frame(INITIAL))
        for logout in (b'{}', b'{"other":{}}', b'{"claudeAiOauth":{}}',
                       b'{"claudeAiOauth":{"accessToken":" "}}'):
            self.path.write_bytes(logout)
            self.receive(b"")
            self.peer.sendall(b"\x01")
            self.path.write_bytes(INITIAL)
            self.receive(INITIAL)
            self.peer.sendall(b"\x01")
        self.finish()

    def test_omit_unrelated_keys_on_save(self):
        self.start(frame(b""))
        self.path.write_bytes(b'{"other":"private","claudeAiOauth":{"accessToken":"synthetic"}}')
        self.receive(INITIAL.rstrip())
        self.peer.sendall(b"\x01")
        self.finish()

    def test_no_ack_is_bounded_and_never_confirms_stop_after_logout(self):
        self.start(frame(b""))
        self.path.write_bytes(INITIAL)
        self.receive(INITIAL)
        self.path.unlink()
        started = time.monotonic()
        self.session.close()
        self.assertLess(time.monotonic() - started, 1)
        self.assertEqual(self.peer.recv(1), b"")

    def test_no_restore_if_directory_is_not_on_tmpfs(self):
        self.mounts.write_text(self.mounts.read_text().replace("tmpfs", "ext4"))
        self.start(frame(INITIAL))
        self.assertFalse(self.path.exists())

    def test_oversize_restore_is_rejected_before_body(self):
        self.start(struct.pack("!I", 65537))
        self.assertEqual(self.peer.recv(1), b"")
        self.assertFalse(self.path.exists())

    def test_partial_bad_or_nonregular_file_does_not_replace_or_clear_saved_copy(self):
        self.start(frame(INITIAL))
        for data in (b"", b'{"unfinished":', b"[]", INITIAL + b" " * 65536):
            self.path.write_bytes(data)
            self.quiet()
        other = self.root / "other"
        other.write_bytes(REFRESH)
        link = self.directory / "link"
        link.symlink_to(other)
        link.replace(self.path)
        self.quiet()
        os.mkfifo(link)
        link.replace(self.path)
        self.quiet()
        link.write_bytes(REFRESH)
        link.replace(self.path)
        self.receive(REFRESH)
        self.peer.sendall(b"\x01")
        self.finish()
        self.assertEqual(self.messages.getvalue(), "")

    def test_replaced_directory_is_not_followed(self):
        self.start(frame(INITIAL))
        self.directory.rename(self.root / "old")
        self.directory.mkdir()
        self.path.write_bytes(REFRESH)
        self.quiet()

    def test_partial_frames_and_early_port_hangup(self):
        read, write = os.read, os.write
        fd = self.port.fileno()
        connected = False

        def fragment(port, size):
            nonlocal connected
            if port == fd:
                if not connected:
                    connected = True
                    raise OSError(errno.EIO, "backend connecting")
                size = min(size, 2)
            return read(port, size)

        ready = False

        def short_write(port, data):
            nonlocal ready
            if port == fd and not ready:
                ready = True
                raise OSError(errno.EIO, "backend connecting")
            return write(port, data[:3] if port == fd else data)

        with patch.object(os, "read", fragment), patch.object(os, "write", short_write):
            self.start(frame(INITIAL))
            self.assertEqual(self.path.read_bytes(), INITIAL)
            self.path.write_bytes(REFRESH)
            self.receive(REFRESH)
            self.peer.sendall(b"\x01")
            self.finish()

    def test_incomplete_restore_times_out_and_never_overwrites(self):
        started = time.monotonic()
        self.start(frame(INITIAL)[:-1])
        self.assertLess(time.monotonic() - started, 1)
        self.assertFalse(self.path.exists())
        self.assertEqual(self.peer.recv(1), b"")

    def test_rejected_save_closes_channel_without_retry_or_disclosure(self):
        self.start(frame(b""))
        self.path.write_bytes(INITIAL)
        self.receive(INITIAL)
        self.peer.sendall(b"\x00")
        self.path.write_bytes(REFRESH)
        self.assertTrue(select.select([self.peer], [], [], 0.5)[0])
        self.assertEqual(self.peer.recv(1), b"")
        self.assertEqual(self.messages.getvalue(), "")
