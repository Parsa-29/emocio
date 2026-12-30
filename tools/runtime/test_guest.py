import gzip
import hashlib
from pathlib import Path
import subprocess
import tempfile
import unittest

from check_guest import check_guest


class GuestTest(unittest.TestCase):
    def test_release_requires_the_current_monitor_even_with_a_valid_catalog_digest(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            terminal = root / 'terminal.py'
            terminal.write_bytes(b'old guest')
            data = subprocess.run(['cpio', '-o', '-H', 'newc'], cwd=root, input=b'terminal.py\n',
                                  capture_output=True, check=True).stdout
            packed = gzip.compress(data)
            digest = hashlib.sha256(packed).hexdigest()
            (root / f'{digest}.initrd.acimg').write_bytes(packed)
            (root / 'catalog.txt').write_text(
                f'emocio-1 5\ninitrd {len(data)} {hashlib.sha256(data).hexdigest()} {len(packed)} {digest} {len(data)}\n')
            check_guest(root, terminal)
            terminal.write_bytes(b'new guest with EMOCIO_PERF')
            with self.assertRaisesRegex(ValueError, 'terminal.py'):
                check_guest(root, terminal)
