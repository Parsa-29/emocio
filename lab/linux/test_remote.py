import unittest
import subprocess
from pathlib import Path
import tunnel

HERE = Path(__file__).resolve().parent

class RemoteTests(unittest.TestCase):
    def test_ephemeral_codex_without_mounting_codex_workspace(self):
        script = (HERE/'terminal.sh').read_text()
        self.assertIn('mount --bind /usr/local/bin/codex run/emocio/codex', script)
        self.assertIn('CODEX_HOME=/run/codex',script)
        self.assertNotIn('workspace.ext4',script)

    def test_sign_in_gate_for_foreground_agents(self):
        session = (HERE/'agent-session').read_text()
        self.assertIn('codex login status >/dev/null', session)
        self.assertIn('claude auth status >/dev/null', session)
        self.assertIn('codex/logout)', session)
        self.assertIn('claude/logout)', session)

    def test_native_remote_network(self):
        for name in ('auth.openai.com','chatgpt.com','api.anthropic.com'):
            self.assertIn((name+':443').encode(),tunnel.TERMINAL)
        self.assertNotIn(b'chatgpt.com:80',tunnel.TERMINAL)
        self.assertNotIn(b'127.0.0.1:443',tunnel.TERMINAL)

    def test_active_project_can_only_narrow_destinations(self):
        import tempfile
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            def hosts():
                return tunnel.project_hosts(root)
            self.assertEqual(hosts(), tunnel.TERMINAL)
            (root/'.active').write_text('demo\n')
            policy = root/'.network'
            policy.mkdir()
            file = policy/'demo'
            file.write_text('github.com:443\n')
            self.assertEqual(hosts(), {b'github.com:443'})
            file.write_text('')
            self.assertEqual(hosts(), set())
            for invalid in ['github.com:444','github.com.fake:443','127.0.0.1:443','github.com:443\n*']:
                file.write_text(invalid)
                self.assertEqual(hosts(), set())
            (root/'.active').write_text('../demo')
            self.assertEqual(hosts(), set())
