import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

SCRIPT = Path(__file__).with_name("supervisor.py")


class SupervisorTest(unittest.TestCase):
    def setUp(self):
        self.work = TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.home = Path(self.work.name)
        for provider in ("codex", "claude"):
            cli = self.home / provider
            cli.write_text("""#!/bin/sh
echo "$*" >> "$HOME/calls"
if [ "$1" != remote-control ]; then
    echo PRIVATE-STATUS
    test ! -e "$HOME/loggedout"
    exit
fi
if [ -e "$HOME/logout" ]; then touch "$HOME/loggedout"; fi
exit "$RESULT"
""")
            cli.chmod(0o700)

    def invoke(self, provider="claude", result=0):
        program = """import runpy,sys,time
pause=time.sleep
time.sleep=lambda seconds: print('wait',seconds) if seconds>=3 else pause(seconds)
runpy.run_path(sys.argv[1],run_name='__main__')"""
        r = subprocess.run([sys.executable, "-I", "-S", "-B", "-c", program, str(SCRIPT)],
            env=dict(HOME=str(self.home), PATH=str(self.home)+":/bin:/usr/bin",
                     AC_AGENT=provider, RESULT=str(result)), text=True, capture_output=True, timeout=6)
        self.assertNotIn("PRIVATE-STATUS", r.stdout+r.stderr)
        return r

    def test_bounded_and_no_task_replay(self):
        r = self.invoke("codex", 1)
        self.assertEqual((self.home/"calls").read_text().splitlines(),
                         ["login status", "remote-control --no-daemon"] * 3)
        self.assertEqual(r.returncode, 1)
        self.assertEqual([s for s in r.stdout.splitlines() if s.startswith("wait")], ["wait 3","wait 10"])

    def test_no_restart_on_orderly_exit_or_cancel(self):
        for result in (0, 130, 143):
            r = self.invoke(result=result)
            self.assertEqual(r.returncode, result, r.stderr)
            self.assertNotIn("wait", r.stdout)
        self.assertEqual((self.home/"calls").read_text().splitlines(), ["auth status", "remote-control"] * 3)

    def test_logout_between_attempts(self):
        (self.home/"logout").touch()
        r = self.invoke(result=1)
        self.assertIn("login claude", r.stdout)
        self.assertEqual((self.home/"calls").read_text().splitlines(), ["auth status","remote-control","auth status"])

    def test_pairing_daemon_or_duplicate(self):
        import fcntl
        fd = os.open(self.home, os.O_RDONLY)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX)
            self.assertIn("already", self.invoke().stdout)
        finally:
            os.close(fd)
        (self.home/".managed").touch()
        self.assertIn("unpair", self.invoke("codex").stdout)
        self.assertFalse((self.home/"calls").exists())
