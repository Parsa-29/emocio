import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import migrate


class Compatibility(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.project = Path(temp.name) / "project"
        self.stage = Path(temp.name) / "out"
        self.skill = self.project / ".agents/skills/sales"
        (self.skill / "references").mkdir(parents=True)
        (self.skill / "SKILL.md").write_text("[Read](./references/demo.md#title) [Site](https://example.invalid)")
        self.reference = self.skill / "references/demo.md"
        self.reference.write_text("# Title")

    def call(self, *args, status=0):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(migrate.main(list(map(str, args))), status, out.getvalue())
        self.assertNotIn("PRIVATE-SAMPLE", out.getvalue())
        return json.loads(out.getvalue())

    def test_review_linked_files_before_copy(self):
        name = str(self.reference.relative_to(self.project))
        scan = self.call("scan", self.project)
        self.assertNotIn(name, scan["files"])
        self.assertEqual(scan["missing_resources"], [name])
        staged = self.call("stage", self.project, self.stage, "--with-references")
        self.assertIn(name, staged["files"])
        self.assertFalse(staged["missing_resources"])
        report = self.call("compatibility", self.stage)
        self.assertEqual(report["skills"][0]["status"], "review")
        self.assertEqual(report["skills"][0]["resources"], 1)

    def test_link_safety_and_unselected_files(self):
        (self.skill / "SKILL.md").write_text(
            "[1](references/../../outside.md) [2](references/secrets.txt) [3](/Users/PRIVATE-SAMPLE)")
        (self.skill / "references/secrets.txt").write_text("PRIVATE-SAMPLE")
        self.assertEqual(len(self.call("scan", self.project, "--with-references")["files"]), 1)
        self.reference.unlink()
        self.reference.symlink_to(self.skill / "SKILL.md")
        (self.skill / "SKILL.md").write_text("[Read](references/demo.md)")
        self.call("stage", self.project, self.stage, "--with-references", status=1)
        self.assertFalse(self.stage.exists())

    def test_static_portability_reports_do_not_activate_mcp(self):
        (self.project / ".mcp.json").write_text(json.dumps({"mcpServers": {
            "one": {"command": "npx", "args": ["PRIVATE-SAMPLE"]},
            "two": {"command": "PRIVATE-SAMPLE"},
            "three": {"command": "/usr/bin/osascript"},
            "four": {"url": "https://example.invalid/PRIVATE-SAMPLE"}}}))
        self.reference.write_text("Use /opt/homebrew/bin/python3")
        with patch("subprocess.Popen", side_effect=AssertionError):
            self.call("stage", self.project, self.stage, "--with-references")
            with patch("shutil.which", return_value=None):
                report = self.call("compatibility", self.stage)
        self.assertEqual(report["skills"][0]["status"], "macOS dependencies")
        rows = {item["id"]: item for item in report["integrations"]}
        self.assertEqual(rows["one"]["missing"], ["npm"])
        self.assertFalse(rows["one"]["enabled"])
        self.assertEqual(rows["two"]["status"], "review Linux command and dependencies")
        self.assertEqual(rows["three"]["status"], "incompatible with Linux")
        self.assertEqual(rows["four"]["status"], "review service and sign in")
        self.assertFalse(any(b"PRIVATE-SAMPLE" in path.read_bytes()
                             for path in self.stage.rglob("*") if path.is_file()))

    def test_large_stage_and_repeated_payload_budget(self):
        for i in range(120):
            skill = self.skill.parent / ("skill-" + str(i))
            skill.mkdir()
            (skill / "SKILL.md").write_text("guide " + str(i) + "x" * 4096)
        self.call("stage", self.project, self.stage)
        self.assertEqual(len(self.call("compatibility", self.stage)["skills"]), 121)
        with patch.object(migrate, "TOTAL_LIMIT", 4096):
            self.call("compatibility", self.stage, status=1)

    def test_unknown_runtime_rejected(self):
        data = dict(id="abc", enabled=False, kind="mcp", transport="local",
                    environment=[], review=[], runtime="../custom")
        with self.assertRaises(migrate.Refused):
            migrate.validate("emocio-review/server.json", json.dumps(data).encode())
