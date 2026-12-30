"""No Android device required for the isolation and failure gates."""
import unittest
from local_journey import verify_device, require_android_success, ready_for_suite


class JourneyTest(unittest.TestCase):
    def test_refuses_other_serial_profile_disk_and_package(self):
        facts = ['emulator-5582', 'Emocio_API_36', '1', '1', '/lab/Emocio_API_36.avd/userdata-qemu.img', '/lab']
        verify_device(*facts)
        for i, wrong in enumerate(['emulator-5580', 'Other', '0', '0', '/lab-old/Emocio_API_36.avd/userdata-qemu.img']):
            with self.assertRaises(ValueError):
                verify_device(*facts[:i], wrong, *facts[i+1:])
        self.assertFalse(ready_for_suite('package:dev.emocio.enrollmentlab\n'))
        self.assertFalse(ready_for_suite('package:dev.emocio\n'))
        self.assertTrue(ready_for_suite('package:com.android.example\n'))

    def test_instrumentation_exit_zero_does_not_hide_failures(self):
        require_android_success('OK (1 test)\n')
        require_android_success('OK (36 tests)\n')
        for bad in ('OK (0 tests)', 'FAILURES!!!', 'Error: no runner', 'OK (1 test)\nINSTRUMENTATION_FAILED'):
            with self.assertRaises(RuntimeError):
                require_android_success(bad)

    def test_rehearsal_requires_lab_pin_to_match(self):
        from local_journey import prepare_onboarding_pin
        from pathlib import Path
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            feed = root/'runtime-feed'
            feed.mkdir()
            (feed/'public.txt').write_bytes(b'lab')
            prepare_onboarding_pin(root)
            prepare_onboarding_pin(root)
            self.assertEqual((root/'onboarding-feed/public.txt').read_bytes(), b'lab')
            (feed/'public.txt').write_bytes(b'other')
            with self.assertRaises(ValueError):
                prepare_onboarding_pin(root)
            self.assertEqual((root/'onboarding-feed/public.txt').read_bytes(), b'lab')

    def test_service_lookup_ignores_unrelated_android_bindings(self):
        import runpy
        from pathlib import Path
        running = runpy.run_path(str(Path(__file__).with_name('check-managed-recovery.py')))['runtime_running']
        other = 'ServiceRecord{abc u0 com.google.android.gms/.SomeService c:com.google.android.gms}'
        self.assertFalse(running(other))
        self.assertTrue(running(other+'\n * ServiceRecord{123 u0 dev.emocio.enrollmentlab/dev.emocio.RuntimeService c:dev.emocio.enrollmentlab}'))

    def test_explicit_scenarios_must_run_and_must_not_be_skipped(self):
        from local_journey import require_one_test
        start = 'INSTRUMENTATION_STATUS_CODE: 1\n'
        finish = 'INSTRUMENTATION_STATUS_CODE: 0\n'
        require_one_test(start + finish)
        for bad in ('', start, start + finish + start + finish,
                    start + 'INSTRUMENTATION_STATUS_CODE: -4\n',
                    start + 'INSTRUMENTATION_STATUS_CODE: -2\n'):
            with self.assertRaises(RuntimeError):
                require_one_test(bad)
