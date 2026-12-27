import unittest
import subprocess
from pathlib import Path
import tunnel

HERE = Path(__file__).resolve().parent

class RemoteTests(unittest.TestCase):
    def invoke(self, mode, fail='', reason='', status='started', managed=False, pin='0123-4567'):
        import tempfile
        import sys
        with tempfile.TemporaryDirectory() as folder:
            home = Path(folder)
            if managed:
                (home / '.managed').touch()
            script = (HERE / 'agent-session').read_text()
            script = script[script.index('umask '):]
            script = script.replace('HOME="/run/ac$AC_AGENT" PATH=/run/emocio:', 'HOME="$HOME" PATH="$HOME":')
            script = script.replace('/run/emocio/supervisor.py', '"$HOME/supervisor.py"')
            (home / 'supervisor.py').symlink_to(HERE / 'supervisor.py')
            (home / 'python3').symlink_to(sys.executable)
            stub = """#!/bin/sh
echo "$*" >> "$HOME/actions"
umask >> "$HOME/masks"
echo TEST-ONLY >&2
if [ "$1 $2" = "$FAIL" ]; then echo "$REASON" >&2; exit 1; fi
case "$1 $2" in
    "remote-control start") echo "$START" ;;
    "remote-control pair") echo "$PAIR" ;;
esac
"""
            for name, content in [('codex', stub), ('timeout', '#!/bin/sh\nshift; exec "$@"')]:
                (home / name).write_text(content)
                (home / name).chmod(0o700)
            import json
            result = subprocess.run(['sh', '-c', script],
                env=dict(HOME=folder, AC_AGENT='codex', AC_MODE=mode, FAIL=fail, REASON=reason,
                         START=json.dumps(dict(daemon=dict(status=status), status='connected')),
                         PAIR=json.dumps(dict(manualPairingCode=pin, pairingCode='TEST-ONLY'))),
                capture_output=True)
            actions = (home / 'actions').read_text().splitlines()
            self.assertEqual((home / '.codex/packages/app-server-daemon/current').readlink(),
                             Path('/run/emocio/codex-package'))
            self.assertEqual((home / '.codex').stat().st_mode & 0o777, 0o700)
            masks = (home / 'masks').read_text().splitlines()
            self.assertTrue(all(int(m, 8) == 0o077 for m in masks))
            self.assertEqual(list(home.glob('.pair.*')), [])
            ready = home / '.pair-ready'
            return result, actions, (home / '.managed').exists(), ready.read_bytes() if ready.exists() else None

    def test_explicit_logout_stops_even_after_interrupted_start(self):
        result, actions, _, _ = self.invoke('logout')
        self.assertEqual(result.returncode, 0)
        self.assertEqual(actions, ['remote-control stop', 'logout'])

    def test_stop_failure_still_logs_out(self):
        result, actions, managed, _ = self.invoke('logout', 'remote-control stop', managed=True)
        self.assertIn('logout', actions)
        self.assertTrue(managed)
        self.assertNotEqual(result.returncode, 0)

    def test_reconnect_never_issues_or_exposes_a_pairing_code(self):
        for status in ("started", "alreadyRunning"):
            result, actions, managed, ready = self.invoke("reconnect", status=status)
            self.assertEqual(result.returncode, 0)
            self.assertEqual(actions, ["login status", "remote-control start --json"])
            self.assertTrue(managed)
            self.assertIsNone(ready)
            self.assertNotIn(b"TEST-ONLY", result.stdout + result.stderr)
        result, actions, _, ready = self.invoke("reconnect", "login status")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(actions, ["login status"])
        self.assertIsNone(ready)

    def test_pair_code_never_in_terminal(self):
        for pin in ('0123-4567', '01234567'):
            result, actions, managed, ready = self.invoke('pair', pin=pin)
            self.assertEqual(result.returncode, 0)
            self.assertNotIn(b'TEST-ONLY', result.stdout + result.stderr)
            self.assertNotIn(b'4567', result.stdout + result.stderr)
            self.assertEqual(ready, b'01234567')
            self.assertTrue(managed)
            self.assertNotIn('remote-control stop', actions)

    def test_manual_code_accepts_ascii_letters_without_echo(self):
        for pin in ('AC42-bD57', 'AC42 bD57', 'AC42bD57', 'ABCD-EFGH'):
            with self.subTest(pin=pin):
                result, _, _, ready = self.invoke('pair', pin=pin)
                self.assertEqual(result.returncode, 0)
                self.assertEqual(ready, pin.replace('-', '').replace(' ', '').encode('ascii'))
                for fragment in (ready[:4], ready[4:], b'TEST-ONLY'):
                    self.assertNotIn(fragment, result.stdout + result.stderr)

    def test_malformed_manual_code_never_uses_full_token(self):
        for pin in (None, '', 12345678, 'ABCD-EFG', 'A1B2-C3D4X', 'ABCD\nEFGH',
                    'ABCD_EFGH', 'A1B2–C3D4', 'ＡBCD-EFGH', 'abcd--efgh'):
            with self.subTest(pin=pin):
                result, _, _, ready = self.invoke('pair', pin=pin)
                self.assertNotEqual(result.returncode, 0)
                self.assertIsNone(ready)
                self.assertNotIn(b'TEST-ONLY', result.stdout + result.stderr)

    def test_terminal_modules_cross_switch_root(self):
        init = (HERE / 'init').read_text()
        copied = next(line.split()[1:-1] for line in init.splitlines()
                      if line.strip().endswith(' /newroot/opt/'))
        source = (HERE / 'terminal.sh').read_text()
        needed = {arg.removeprefix('/opt') for line in source.splitlines()
                  if line.startswith('cp ') for arg in line.split()
                  if arg.startswith('/opt/') and arg.endswith('.py')}
        self.assertTrue({'/devtools.py', '/supervisor.py', '/dashboard.py'} <= needed)
        self.assertEqual(set(), needed.difference(copied))

    def test_terminal_default_hostname(self):
        import tempfile
        script = (HERE / 'terminal.sh').read_text()
        setup = script.split('ip link set lo up\n', 1)[1].split('echo "AC LINUX', 1)[0]
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "hostname"
            for old, expected in (('(none)', 'Emocio'), ('', 'Emocio'), ('lab-two', 'lab-two')):
                with self.subTest(name=old):
                    target.write_text(old + '\n')
                    subprocess.run(['sh', '-ec', setup.replace('/proc/sys/kernel/hostname', './hostname')],
                                   cwd=folder, check=True)
                    self.assertEqual(target.read_text(), expected + '\n')

    def test_direct_remote_refuses_existing_daemon(self):
        result, actions, _, _ = self.invoke("remote", managed=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertNotIn("remote-control --no-daemon", actions)

    def test_remote_umask(self):
        self.assertEqual(self.invoke("remote")[0].returncode, 0)
        for mode in ('unpair', 'login'):
            self.assertEqual(self.invoke(mode, managed=True)[0].returncode, 0)

    def test_start_failed_no_stop_or_leak(self):
        for reason, diagnostic in [('this CLI has no complete local package', b'package'),
                                   ('socket parent must be owned', b'socket'),
                                   ('connection is errored', b'network'),
                                   ('unauthorized', b'login'),
                                   ('other', b'daemon')]:
            result, actions, managed, ready = self.invoke('pair', 'remote-control start', reason)
            self.assertNotEqual(result.returncode, 0)
            self.assertNotIn(b'TEST-ONLY', result.stdout + result.stderr)
            self.assertIn(diagnostic, (result.stdout + result.stderr).lower())
            self.assertNotIn('remote-control stop', actions)
            self.assertFalse(managed)
            self.assertIsNone(ready)

    def test_pair_failure_only_stops_own_start(self):
        for status in ('alreadyRunning', 'started', 'bootstrapped'):
            for fail, pin in [('remote-control pair', '0123-4567'), ('', '12345678 ERROR')]:
                result, actions, managed, ready = self.invoke('pair', fail, status=status, pin=pin)
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn(b'TEST-ONLY', result.stdout + result.stderr)
                self.assertEqual('remote-control stop' in actions, status != 'alreadyRunning')
                self.assertFalse(managed)
                self.assertIsNone(ready)

    def test_ephemeral_codex_without_mounting_codex_workspace(self):
        script = (HERE/'terminal.sh').read_text()
        self.assertIn('mount --bind /opt/codex-package run/emocio/codex-package', script)
        self.assertIn('remount,bind,ro run/emocio/codex-package', script)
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
