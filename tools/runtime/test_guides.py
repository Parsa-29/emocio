"""Host-only checks for the public Emocio instructions. No device access."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
GUIDES = ROOT / "docs" / "guides"


class GuideTest(unittest.TestCase):
    def test_command_examples_match_cli(self):
        help_text = subprocess.check_output(["sh", "lab/linux/emocio", "help"], cwd=ROOT, text=True)
        self.assertIn("emocio mcp serve", (GUIDES / "api.md").read_text())
        self.assertRegex(help_text, r"emocio mcp .*\bserve\b")
        for guide in GUIDES.rglob("*.md"):
            text = guide.read_text()
            for command in re.findall(r"(?:^|`)emocio ([a-z]+)", text, re.M):
                self.assertRegex(help_text, rf"\b{command}\b", str(guide))
            for link in re.findall(r"\]\(([^):#]+\.md)\)", text):
                self.assertTrue((guide.parent / link).is_file(), (guide, link))

    def test_install_guard_checks_emocio_profile_before_contacting_guest(self):
        with tempfile.TemporaryDirectory() as folder:
            adb = Path(folder) / "adb"
            adb.write_text("""#!/bin/sh
case "$*" in
  "-s emulator-5580 emu avd name") echo "$PROFILE" ;;
  "-s emulator-5580 shell getprop ro.kernel.qemu") echo "profile accepted"; echo reached >&2; exit 1 ;;
  *) echo unexpected >&2; exit 1 ;;
esac
""")
            adb.chmod(0o700)
            for profile, expected in [("Emocio_API_36", "reached"), ("Other_API_36", "")]:
                result = subprocess.run(["sh", "tools/runtime/check-installer.sh"], cwd=ROOT,
                                        env={"PATH": folder + os.pathsep + "/usr/bin:/bin",
                                             "PROFILE": profile}, text=True, capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stderr.strip(), expected)


if __name__ == "__main__":
    unittest.main()
