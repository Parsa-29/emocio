import fcntl
from pathlib import Path
import tempfile
import unittest
import terminal


class AgentDashboardTest(unittest.TestCase):
    def test_session_metadata_not_credential_contents(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for path in ('run/accodex/.codex', 'run/acclaude/.claude', 'run/emocio', 'usr/bin'):
                (root / path).mkdir(parents=True)
            codex = root / 'run/emocio/codex'
            codex.write_text('test')
            codex.chmod(0o755)
            self.assertEqual(terminal.agent_snapshot(root), 'AC AGENTS 100 000')
            home = root / 'run/accodex'
            auth = home / '.codex/auth.json'
            auth.write_text('sensitive fixture')
            (home / '.managed').touch()
            self.assertEqual(terminal.agent_snapshot(root), 'AC AGENTS 112 000')
            auth.unlink()
            auth.symlink_to(codex)
            self.assertEqual(terminal.agent_snapshot(root), 'AC AGENTS 102 000')
            import os
            fd = os.open(home, os.O_RDONLY)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX)
                self.assertEqual(terminal.agent_snapshot(root), 'AC AGENTS 101 000')
            finally:
                os.close(fd)
