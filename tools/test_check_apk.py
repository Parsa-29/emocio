import runpy
import struct
import unittest
from pathlib import Path


class ApkTest(unittest.TestCase):
    def test_all_loads_must_have_compatible_alignment(self):
        check = runpy.run_path(str(Path(__file__).with_name("check-apk.py")))["check_elf"]
        def image(align=16384, address=0, machine=183):
            header = struct.pack("<16sHHIQQQIHHHHHH", b"\x7fELF\x02\x01", 3, machine, 1, 0, 64,
                                 0, 0, 64, 56, 2, 0, 0, 0)
            load = struct.Struct("<II6Q")
            return header + load.pack(1, 5, 0, 0, 0, 0, 0, 65536) + load.pack(1, 6, 0, address, 0, 0, 0, align)
        check(image())
        for data in [image(4096), image(address=4096), image(machine=62), image()[:-1]]:
            with self.assertRaises(ValueError):
                check(data)


class GuestBenchmarkTest(unittest.TestCase):
    def test_bounded_probe_reads_no_workspace(self):
        import sys
        from unittest.mock import patch
        with patch.object(sys, "path", [str(Path(__file__).resolve().parents[1] / "lab/linux"), *sys.path]):
            import terminal
        row = terminal.benchmark()
        self.assertEqual(len(row), 3)
        self.assertTrue(all(0 <= ms < 60000 for ms in row))
