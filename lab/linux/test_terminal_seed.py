import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import package_runtime as runtime
import tunnel


class TerminalSeedTest(unittest.TestCase):
    def test_no_implicit_network_for_offline_or_corrupt_archive(self):
        with TemporaryDirectory() as tmp, patch("prepare.download") as dl:
            root = Path(tmp)
            with self.assertRaises(FileNotFoundError):
                runtime.terminal_archive(root, True)
            (root / runtime.ALPINE_ROOT).write_bytes(b"corrupt")
            with self.assertRaises(ValueError):
                runtime.terminal_archive(root, True)
            dl.assert_not_called()

    def test_terminal_endpoints_are_separate(self):
        self.assertIn(b"dl-cdn.alpinelinux.org:443", tunnel.TERMINAL)
        self.assertIn(b"downloads.claude.ai:443", tunnel.TERMINAL)
        self.assertNotIn(b"api.anthropic.com:443", tunnel.ALLOWED)
        self.assertNotIn(b"api.openai.com:443", tunnel.TERMINAL)
        self.assertNotIn(b"api.anthropic.com:80", tunnel.TERMINAL)
