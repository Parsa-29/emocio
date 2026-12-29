import runpy
import shutil
import subprocess
import tempfile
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

    def test_production_config_requires_invitation_flow_and_no_lab_flags(self):
        checker = runpy.run_path(str(Path(__file__).with_name("check-apk.py")))
        version, code = checker["read_version"]()
        fields = {
            'APPLICATION_ID': '"dev.emocio"', 'BUILD_TYPE': '"release"',
            'RUNTIME_BASE': '"https://download.emocio.dev/"', 'RUNTIME_KEY': '"pin"',
            'VERSION_NAME': f'"{version}"', 'VERSION_CODE': code,
            'DEBUG': 'false', 'PHONE_PILOT': 'true', 'PRODUCTION_RUNTIME': 'true',
            'PRODUCTION_RELAY': 'true', 'DEVICE_ENROLLMENT': 'true', 'SELF_SERVICE': 'true',
            'INSTALLER_LAB': 'false', 'ENROLLMENT_LAB': 'false', 'AVD_HOST': '""',
            'AVD_ADDRESS': '""', 'LAB_BROWSER_BASE': '""', 'LAB_RELAY': '""',
        }
        def report(values):
            return "  Class descriptor  : 'Ldev/emocio/BuildConfig;'\n  Static fields     -\n" + "".join(
                f"      name          : '{key}'\n      type          : 'Z'\n      value         : {value}\n"
                for key, value in values.items()) + "  Instance fields   -\n"
        validate = checker['validate_config']
        validate(report(fields), 'https://download.emocio.dev/', 'pin')
        for key in fields:
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate(report({**fields, key: 'true' if fields[key] == 'false' else 'false'}),
                         'https://download.emocio.dev/', 'pin')

    def test_beta_refuses_lab_relay_and_enrollment_endpoints(self):
        validate = runpy.run_path(str(Path(__file__).with_name("check-apk.py")))["validate_release"]
        base = 'https://download.emocio.dev/'
        code = b'https://download.emocio.dev/ pin https://app.emocio.dev/d/ https://relay.emocio.dev/enroll'
        validate({'classes.dex': code}, base, 'pin')
        for endpoint in ('127.0.0.1:19444', '127.0.0.1:19446', ':19443', 'emocio.example.invalid',
                         'emocio-relay.example.invalid', 'download.example.invalid'):
            with self.subTest(endpoint=endpoint), self.assertRaises(ValueError):
                validate({'classes.dex': code + endpoint.encode('utf-16-le')}, base, 'pin')
        with self.assertRaises(ValueError):
            validate({'classes.dex': code.replace(b'/enroll', b'')}, base, 'pin')

    def test_badging_must_match_dex_version_and_application_id(self):
        checker = runpy.run_path(str(Path(__file__).with_name("check-apk.py")))
        version, code = checker["read_version"]()
        report = f"package: name='dev.emocio' versionCode='{code}' versionName='{version}' platformBuildVersionCode='36'"
        validate = checker['validate_badging']
        validate(report)
        for bad in (report.replace('dev.emocio', 'dev.emocio.phone'), report.replace(version, 'wrong'),
                    report.replace(f"'{code}'", "'0'"), report + "\napplication-debuggable"):
            with self.assertRaises(ValueError):
                validate(bad)

    def test_prepare_draft_uses_only_the_version_file(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / 'tools').mkdir()
            for file in ('release.sh', 'check-apk.py'):
                shutil.copyfile(Path(__file__).with_name(file), root / 'tools' / file)
            def prepare(source):
                (root / 'version.properties').write_text(source)
                return subprocess.run(['sh', 'tools/release.sh', 'prepare'], cwd=root,
                                      text=True, capture_output=True)
            fixture = 'versionName=5.7.1-beta.4\nversionCode=19\n'
            result = prepare(fixture)
            self.assertEqual(result.returncode, 0, result.stderr)
            draft = root / 'build/release-candidate/draft.md'
            text = draft.read_text()
            for expected in ('v5.7.1-beta.4', 'versionCode 19', 'Emocio-5.7.1-beta.4.apk.sha256'):
                self.assertIn(expected, text)
            self.assertNotIn(str(root), text)
            for invalid in (fixture.replace('19', '0'), fixture.replace('19', '2100000001'),
                            fixture.replace('5.7.1', '../bad'), fixture.replace('5.7.1', '05.7.1'),
                            fixture.replace('beta.4', 'beta.1234567890'), fixture + 'versionCode=20\n', ''):
                self.assertNotEqual(prepare(invalid).returncode, 0)
