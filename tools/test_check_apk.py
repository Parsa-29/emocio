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


class ReleaseTest(unittest.TestCase):
    def test_signer_must_match_pin_and_never_be_debug(self):
        validate = runpy.run_path(str(Path(__file__).with_name("check-apk.py")))["validate_signer"]
        pin = 'a' * 64
        report = "Signer #1 certificate DN: CN=Emocio\nSigner #1 certificate SHA-256 digest: " + pin + "\n"
        validate(report, pin)
        for text in [report.replace('Emocio', 'Android Debug'), report + report, '', report.replace(pin,'f'*64)]:
            with self.assertRaises(ValueError):
                validate(text, pin)

    def test_thin_release_has_no_debug_endpoints_or_images(self):
        validate = runpy.run_path(str(Path(__file__).with_name("check-apk.py")))["validate_release"]
        good = b'https://download.emocio.dev/v1/ ' + b'pin-value'
        with self.assertRaises(ValueError):
            validate({'classes.dex': good}, 'https://download.emocio.dev/v1/', 'pin-value')
        good += b' https://app.emocio.dev/d/ relay.emocio.dev'
        validate({'classes.dex': good}, 'https://download.emocio.dev/v1/', 'pin-value')
        for bad in [{'classes.dex': good + b'10.0.2.2'}, {'res/xml/remote_lab.xml': b''},
                    {'assets/runtime/linux.ext4.acimg': b''}, {'classes.dex': b'no pin'}]:
            with self.assertRaises(ValueError):
                validate({'classes.dex': good, **bad}, 'https://download.emocio.dev/v1/', 'pin-value')
