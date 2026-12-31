"""No host cgroup access. Model the private guest controller with temporary files."""
import contextlib
import io
from pathlib import Path
import socket
import tempfile
import unittest
from unittest.mock import patch

import terminal


class ThermalControlTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.group = self.root / 'emocio-jobs'
        (self.root / 'cgroup.controllers').write_text('cpu memory\n')

    def test_only_the_blocked_shell_enters_the_workload_group(self):
        self.assertEqual(self.group, terminal.attach_jobs(75, self.root))
        self.assertEqual('+cpu', (self.root / 'cgroup.subtree_control').read_text().strip())
        self.assertEqual('75', (self.group / 'cgroup.procs').read_text().strip())

    def test_missing_controller_never_reports_throttling(self):
        (self.root / 'cgroup.controllers').write_text('cpuset memory\n')
        self.assertIsNone(terminal.attach_jobs(75, self.root))
        self.assertFalse(self.group.exists())
        self.assertEqual('unavailable', terminal.set_power(None, b'POWER 1'))
        self.assertEqual('unavailable', terminal.set_power(self.group, b'POWER 1'))

    def test_fixed_control_values_and_readback(self):
        self.group.mkdir()
        quota = self.group / 'cpu.max'
        for level, value in [('1', '70000'), ('2', '35000'), ('0', 'max')]:
            self.assertEqual(level, terminal.set_power(self.group, ('POWER ' + level).encode()))
            self.assertEqual(value + ' 100000', quota.read_text().strip())
        for bad in [b'POWER 3', b'POWER 01', b'POWER 1 extra', b'POWER 1\x00', b'POWER /tmp']:
            self.assertIsNone(terminal.set_power(self.group, bad))
        self.assertEqual('max 100000', quota.read_text().strip())
        with patch.object(Path, 'read_text', return_value='max 100000\n'):
            self.assertEqual('unavailable', terminal.set_power(self.group, b'POWER 2'))

    def test_serial_only_and_stop_wins_over_pending_quota(self):
        self.group.mkdir()
        with contextlib.ExitStack() as stack:
            fds = [stack.enter_context(s) for _ in range(4) for s in socket.socketpair()]
            events = io.StringIO()
            with patch.object(terminal.os, 'read', side_effect=[b'PO', b'WER 2\r\nPOWER 13\n', b'POWER 0\nSTOP\n']), \
                    patch.object(terminal.select, 'select', return_value=([fds[0].fileno()], [], [])), \
                    contextlib.redirect_stdout(events):
                terminal.relay(*(s.fileno() for s in fds[::2]), jobs=self.group)
            self.assertEqual('AC READY\nEMOCIO_POWER 2\n', events.getvalue())
            self.assertEqual('35000 100000', (self.group / 'cpu.max').read_text().strip())

    def test_workspace_helper_inherits_budget_before_chroot(self):
        with patch.object(terminal.subprocess, 'run') as run:
            run.return_value.stdout = b'EMOCIO-DESK:abc'
            run.return_value.returncode = 0
            self.assertEqual(b'x'*16+b'abc', terminal.desk_request(b'x'*16+b'abc', 'local', self.group))
            args = run.call_args.args[0]
            self.assertIn(str(self.group / 'cgroup.procs'), args)
            self.assertNotIn('abc', ' '.join(args))
            self.assertEqual(b'abc', run.call_args.kwargs['input'])
