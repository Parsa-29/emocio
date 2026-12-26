import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

CLI = Path(__file__).with_name('cli.py').resolve()
GUEST = CLI.parents[2] / 'lab/linux/project_sync.py'


class Sync(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.base, self.mac, self.guest, self.merged, self.snap = [
            self.root / n for n in ('base','mac','guest','merged','snap')]
        for path in (self.mac, self.guest):
            (path / 'src').mkdir(parents=True)
            for name in ('src/a', 'b', 'c'):
                (path / name).write_text('initial')
        self.info = self.cli('export', self.mac, self.base, '--plain',
                             '--file', 'src/a', '--file', 'b', '--file', 'c')

    def cli(self, *args, fail=False):
        p = subprocess.run([sys.executable, '-I', '-B', CLI, *args], capture_output=True)
        self.assertEqual(p.returncode, int(fail), p.stderr)
        return json.loads(p.stdout) if not fail else None

    def snapshot(self, *names):
        command = [sys.executable, '-I', '-B', GUEST, *(names or ('b','src/a','c'))]
        preview = subprocess.run(command, cwd=self.guest, capture_output=True)
        self.assertEqual(preview.returncode, 0, preview.stderr)
        self.assertNotIn(b'\x1b', preview.stdout)
        output = subprocess.check_output([*command, '--confirm'], cwd=self.guest)
        raw = output.split(b'\x1b]7717;',1)[1].split(b'\x07',1)[0]
        pin, data = raw.split(b';',1)
        self.assertEqual(hashlib.sha256(data).hexdigest().encode(),pin)
        self.assertIn(pin, preview.stdout)
        self.snap.write_bytes(data)
        return ('sync', self.mac, self.merged, '--base', self.base,
                '--snapshot', self.snap, '--sha256', pin.decode())

    def test_merge_both_directions_delete_and_repeat(self):
        self.assertIn('sha256', self.info)
        (self.mac/'src/a').write_text('mac')
        (self.guest/'b').write_text('guest')
        (self.guest/'c').unlink()
        args = self.snapshot()
        plan = self.cli(*args)
        self.assertFalse(self.merged.exists())
        self.assertEqual(plan['deleted'], ['c'])
        self.cli(*args, '--approve', plan['approval'])
        self.assertEqual((self.merged/'b').read_text(), 'guest')
        self.assertEqual((self.merged/'src/a').read_text(), 'mac')
        self.assertFalse((self.merged/'c').exists())
        self.assertTrue((self.mac/'c').exists())
        self.cli(*args, '--approve', plan['approval'], fail=True)
        self.assertEqual(plan, self.cli(*args))

    def test_conflicts_keep_both_edit_and_delete(self):
        (self.mac/'b').write_text('local')
        (self.guest/'b').write_text('other')
        (self.mac/'c').unlink()
        (self.guest/'c').write_text('new')
        args = self.snapshot()
        self.assertEqual(self.cli(*args)['conflicts'], ['b','c'])
        self.cli(*args,'--approve','invalid',fail=True)
        self.assertFalse(self.merged.exists())
        self.assertEqual((self.mac/'b').read_text(),'local')
        self.assertEqual((self.guest/'b').read_text(),'other')

    def test_missing_selection_or_corrupt_snapshot_is_never_a_delete(self):
        self.cli(*self.snapshot('b'), '--approve','invalid',fail=True)
        args = self.snapshot()
        self.snap.write_bytes(self.snap.read_bytes()[:-1])
        self.cli(*args,'--approve','invalid',fail=True)
        self.assertFalse(self.merged.exists())

    def test_review_expires_on_mac_or_baseline_change(self):
        args = self.snapshot()
        plan = self.cli(*args)
        self.assertEqual(plan['base_sha256'], self.info['sha256'])
        self.assertIn('approval', plan)
        for root in (self.mac, self.base):
            (root/'b').write_text('changed')
            self.cli(*args, '--approve', plan['approval'], fail=True)
            self.assertFalse(self.merged.exists())
            (root/'b').write_text('initial')

    def test_extra_file_requires_a_new_selection(self):
        (self.guest/'extra').write_text('new')
        self.cli(*self.snapshot('b', 'src/a', 'c', 'extra'), fail=True)

    def test_selected_git_hashes_without_running_project_code(self):
        # Use a missing .git directory to ensure this option refuses a non-checkout.
        args = ('export', self.mac, self.merged, '--plain', '--file', 'src/a', '--compare-git')
        self.cli(*args, fail=True)
        self.assertFalse(self.merged.exists())
