import unittest
import subprocess
from pathlib import Path
import tunnel

HERE = Path(__file__).resolve().parent

class RemoteTests(unittest.TestCase):
    def invoke(self, mode, fail=''):
        import tempfile
        with tempfile.TemporaryDirectory() as folder:
            home = Path(folder)
            (home / '.managed').touch()
            script = (HERE / 'agent-session').read_text().split('case "$AC_AGENT/$AC_MODE" in')[1]
            stub = """
set -eu
timeout() { shift; "$@"; }
codex() {
  echo "$*" >> "$HOME/actions"
  if [ "$*" = "remote-control pair" ]; then echo TEST-ONLY; fi
  if [ "$*" = "$FAIL" ]; then return 1; fi
  return 0
}
case "$AC_AGENT/$AC_MODE" in"""
            result = subprocess.run(['sh', '-c', stub + script.replace('exec codex', 'codex')],
                env=dict(HOME=folder, AC_AGENT='codex', AC_MODE=mode, FAIL=fail, PATH='/usr/bin:/bin'),
                capture_output=True)
            actions = (home / 'actions').read_text().splitlines()
            return result, actions, (home / '.managed').exists(), (home / '.pair-ready').exists()

    def test_stop_failure_still_logs_out(self):
        result, actions, managed, _ = self.invoke('logout', 'remote-control stop')
        self.assertIn('logout', actions)
        self.assertTrue(managed)
        self.assertNotEqual(result.returncode, 0)

    def test_pair_code_never_in_terminal(self):
        for failure in ('', 'remote-control pair'):
            result, actions, managed, ready = self.invoke('pair', failure)
            self.assertNotIn(b'TEST-ONLY', result.stdout + result.stderr)
            self.assertEqual(ready, not failure)
            self.assertEqual(managed, not failure)
            if failure:
                self.assertIn('remote-control stop', actions)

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
