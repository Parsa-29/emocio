"""Run the release gate against an isolated fake SDK, never a real key or a network."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


class CandidateTest(unittest.TestCase):
    def setUp(self):
        self.scratch = tempfile.TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.root = root = Path(self.scratch.name)
        (root / 'tools').mkdir()
        for name in ('release.sh', 'check-apk.py'):
            shutil.copyfile(Path(__file__).with_name(name), root / 'tools' / name)
        (root / 'version.properties').write_text("versionName=7.2.0-beta.9\nversionCode=45\n")
        self.out = root / 'build/release-candidate'
        self.sdk = root / 'sdk'
        self.bin = self.sdk / 'build-tools/36.0.0'
        self.bin.mkdir(parents=True)
        self.tool(root / 'gradlew', """
case " $* " in *" --offline "*) ;; *) exit 42 ;; esac
case "$*" in
 *assembleDebug*) mkdir -p app/build/outputs/apk/debug
     echo debug > app/build/outputs/apk/debug/app-debug.apk ;;
 *assembleRelease*) mkdir -p app/build/outputs/apk/release
     echo unsigned > app/build/outputs/apk/release/app-release-unsigned.apk ;;
 *) exit 43 ;;
esac""")
        self.tool(self.bin / 'java', 'mkdir "$3"; echo synthetic >"$3/public.txt"')
        self.tool(self.bin / 'node', 'case "$*" in *--input-type*) echo 6;; esac')
        self.tool(self.bin / 'zipalign', ':')
        self.tool(self.bin / 'aapt', """
echo 'dev.emocio:bool/hosted_relay: t=0x12 d=0xffffffff'
echo 'dev.emocio:bool/sealed_lab: t=0x12 d=0x00000000'""")
        self.tool(self.bin / 'apksigner', 'exit 44')
        self.tool(self.bin / 'python3', """
case "$*" in
  *--draft*) exec "$REAL_PY" "$@" ;;
  *--release*) test "$SIMULATE" != reject ;;
esac""")

    def tool(self, path, body):
        path.write_text('#!/bin/sh\nset -eu\necho "$0 $*" >> calls\n' + body + '\n')
        path.chmod(0o700)

    def gate(self, simulate="pass"):
        import sys
        return subprocess.run(['sh', 'tools/release.sh', 'candidate'], cwd=self.root,
                              env=dict(PATH=f"{self.bin}:/usr/bin:/bin", ANDROID_HOME=str(self.sdk),
                                       SIMULATE=simulate, REAL_PY=sys.executable, HOME=str(self.root)),
                              capture_output=True, text=True)

    def test_builds_offline_with_disposable_feed_and_never_requests_a_signer(self):
        result = self.gate()
        self.assertEqual(result.returncode, 0, result.stderr)
        calls = (self.root / 'calls').read_text()
        for expected in ('testDebugUnitTest', 'testReleaseUnitTest', 'lintRelease', 'lintDebug',
                         ' 6 --lab', 'check_guest.py', '--release https://download.example.invalid/ synthetic'):
            self.assertIn(expected, calls)
        self.assertNotIn('apksigner', calls)
        self.assertIn('v7.2.0-beta.9', (self.out / 'draft.md').read_text())
        self.assertFalse((self.out / 'Emocio-unsigned.apk').exists())
        apk = self.out / 'Emocio-REHEARSAL-unsigned.apk'
        self.assertTrue(apk.is_file())
        subprocess.run(['shasum', '-a', '256', '-c', apk.name + '.sha256'], cwd=self.out, check=True)
        self.assertFalse(list(self.root.rglob('public.txt')))

    def test_bad_apk_prevents_completion_without_disturbing_operator_payload(self):
        self.out.mkdir(parents=True)
        payload = self.out / 'Emocio-unsigned.apk'
        payload.write_bytes(b'operator')
        result = self.gate('reject')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('--release', (self.root / 'calls').read_text())
        self.assertEqual(payload.read_bytes(), b'operator')
        self.assertFalse((self.out / 'Emocio-REHEARSAL-unsigned.apk').exists())
        self.assertFalse(list(self.root.rglob('public.txt')))
