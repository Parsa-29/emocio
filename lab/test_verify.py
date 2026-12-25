"""Exercise the independent verifier through the same CLI as the emulator check."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

LAB = Path(__file__).resolve().parent
SAMPLE = LAB / "checkout" / "shipping.py"
VERIFY = LAB / "control" / "verify.py"
ORIGINAL = b"def shipping_fee(total):\n    return 0 if total > 10000 else 500\n"
FIXED = ORIGINAL.replace(b">", b">=")


class VerifyTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory(dir=LAB)
        self.addCleanup(work.cleanup)
        self.candidate = Path(work.name) / "shipping.py"

    def verify(self, *paths):
        return subprocess.run(
            [sys.executable, "-I", "-B", VERIFY, *paths],
            cwd=self.candidate.parent,
            capture_output=True,
            text=True,
            timeout=5,
        )

    def test_sample_fails_at_the_threshold(self):
        self.assertTrue(SAMPLE.is_file())
        self.assertEqual(SAMPLE.read_bytes(), ORIGINAL)
        result = self.verify(SAMPLE)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertEqual(result.stdout, "FAIL 10000 expected=0 got=500\n")

    def test_inclusive_threshold_passes(self):
        self.candidate.write_bytes(FIXED)
        result = self.verify(self.candidate)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, "PASS 6\n")

    def test_always_free_fails_below_threshold(self):
        self.candidate.write_bytes(b"def shipping_fee(total):\n    return 0\n")
        result = self.verify(self.candidate)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("FAIL 0 expected=500 got=0\n", result.stdout)

    def test_extra_code_rejected_without_execution(self):
        self.candidate.write_bytes(FIXED + b"open('executed', 'w').close()\n")
        result = self.verify(self.candidate)
        self.assertFalse(self.candidate.with_name("executed").exists())
        self.assertEqual(result.returncode, 2)
        self.assertIn("REJECT", result.stderr)
        self.assertEqual(result.stdout, "")

    def test_line_endings_must_match_exactly(self):
        self.candidate.write_bytes(FIXED.replace(b"\n", b"\r\n"))
        result = self.verify(self.candidate)
        self.assertEqual(result.returncode, 2)
        self.assertIn("REJECT", result.stderr)

    def test_missing_input_fails_closed(self):
        for paths in ((), (self.candidate,)):
            with self.subTest(paths=paths):
                result = self.verify(*paths)
                self.assertEqual(result.returncode, 2)
                self.assertIn("REJECT", result.stderr)
                self.assertEqual(result.stdout, "")


if __name__ == "__main__":
    unittest.main()
