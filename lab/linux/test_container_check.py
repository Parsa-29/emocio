import tempfile
import unittest
from pathlib import Path
import container_check as check

class Containers(unittest.TestCase):
    def test_input(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            (path/'sample.py').write_text('x = 7')
            (path/'check.py').write_text('from sample import x\nassert x == 7')
            msg = check.source(path)
            self.assertIn(b'x = 7', msg)
            (path/'sample.py').unlink()
            (path/'sample.py').symlink_to(path/'check.py')
            with self.assertRaises(OSError):
                check.source(path)

    def test_restrictions(self):
        args = check.command()
        self.assertEqual('0.35', args[args.index('--cpus') + 1])
        for flag in ('--read-only', 'none','--cap-drop','ALL','--pull','never','--memory','--pids-limit'):
            self.assertIn(flag,args)
        self.assertFalse(any('mount' in arg or 'volume' in arg for arg in args))
        self.assertTrue(check.valid(b'print(1)'))
        self.assertFalse(check.valid(b''))
        self.assertFalse(check.valid(b'x'*65537))
        self.assertFalse(check.valid(b'bad\0source'))
