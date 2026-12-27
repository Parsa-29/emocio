"""Synthetic data only. Never read host credentials or execute the selected files."""
from contextlib import redirect_stdout, chdir
from pathlib import Path
from tempfile import TemporaryDirectory
from io import StringIO
import hashlib
import json
import os
import subprocess
import sys
import unittest
from unittest.mock import patch

import dashboard


class DashboardTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.enterContext(chdir(temp.name))

    def test_overview_is_bounded_and_identifies_guest_project(self):
        Path('shop').mkdir()
        with chdir('shop'), patch.object(dashboard, 'PROC', Path('.')):
            Path('meminfo').write_text('MemTotal: 4096 kB\nMemAvailable: 3072 kB\n')
            Path('uptime').write_text('900.6 52.9\n')
            info = dashboard.overview()
            self.assertEqual(info['project'], 'shop')
            self.assertEqual(info['freeMiB'], 3)
            self.assertEqual(info['uptime'], 900)
            self.assertGreater(info['diskMiB'], 0)
            self.assertLess(len(json.dumps(info)), 512)

    def test_preview_emits_only_changed_versions_with_correct_digest(self):
        path = Path('index.html')
        path.write_text('<p>hello</p>')
        result = StringIO()
        def tick():
            yield
            yield
            path.write_text('<p>hello again</p>')
            yield
        with redirect_stdout(result):
            dashboard.preview(['index.html'], tick())
        records = result.getvalue().split('\x1b]7717;')
        self.assertEqual(len(records), 3)
        for record in records[1:]:
            pin, body = record.split('\x07')[0].split(';')
            self.assertEqual(hashlib.sha256(body.encode()).hexdigest(), pin)
            self.assertEqual(json.loads(body)[0][0], 'index.html')

    def test_cli_requires_confirmation_before_watch(self):
        result = subprocess.run([sys.executable, '-I', '-B', '-S', dashboard.__file__,
                                 'preview', 'index.html'], capture_output=True, timeout=5)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b'--confirm', result.stderr)
        self.assertFalse(result.stdout)

    def test_preview_rechecks_links_after_every_change(self):
        entry = Path('index.html')
        entry.write_text('first')
        Path('other.html').write_text('second')
        def tick():
            yield
            entry.unlink()
            entry.symlink_to('other.html')
            yield
        result = StringIO()
        with redirect_stdout(result), self.assertRaises(OSError):
            dashboard.preview(['index.html'], tick())
        self.assertEqual(result.getvalue().count('\x1b]7717;'), 1)

    def test_preview_rejects_unsafe_inputs(self):
        Path('index.html').write_text('demo')
        Path('link.html').symlink_to('index.html')
        os.link('index.html', 'duplicate.html')
        Path('bad.html').write_text('Bearer not-a-real-token')
        Path('style.css').write_text('p { color: red; }')
        result = StringIO()
        with redirect_stdout(result):
            for files in (['link.html'], ['index.html'], ['bad.html'], ['style.css'],
                          ['.env'], ['../bad.html'], ['a.js'], ['missing.html']):
                with self.assertRaises((ValueError, OSError)):
                    dashboard.preview(files, [0])
        self.assertNotIn('\x1b]', result.getvalue())
