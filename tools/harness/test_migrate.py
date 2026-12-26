import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import migrate


class HarnessTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.mac, self.linux, self.stage, self.base = [
            root / name for name in ("mac", "linux", "stage", "base.json")]
        self.mac.mkdir()
        self.linux.mkdir()
        self.sync = ("sync", self.mac, self.linux, self.base)
        self.load = ("import", self.stage, self.linux)

    def test_guest_group_can_read_but_other_users_cannot(self):
        path = self.linux / "skills" / "example" / "SKILL.md"
        with patch.object(migrate, "SHARED_PROJECT", True):
            migrate.publish(path, None, b"example")
        self.assertEqual(path.stat().st_mode & 0o777, 0o660)
        self.assertEqual(path.parent.stat().st_mode & 0o777, 0o770)
        private = self.mac / "AGENTS.md"
        migrate.publish(private, None, b"private")
        self.assertEqual(private.stat().st_mode & 0o777, 0o600)

    def put(self, root, path, text):
        target = root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(text.encode())
        return target

    def call(self, *args, status=0):
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            result = migrate.main(list(map(str, args)))
        raw = output.getvalue()
        self.assertNotIn("SYNTHETIC_VALUE", raw)
        self.assertEqual(status, result, raw)
        return json.loads(raw)

    def apply(self, *args):
        plan = self.call(*args)
        return self.call(*args, "--apply", plan["approval"])

    def test_invalid_formats_report_paths_without_contents(self):
        self.put(self.mac, ".mcp.json", '{"SYNTHETIC_VALUE":}')
        self.put(self.mac, ".codex/config.toml", 'SYNTHETIC_VALUE = ]')
        self.put(self.mac, ".claude/settings.json", '{"hooks":{},"hooks":{}}')
        report = self.call("scan", self.mac, status=1)
        self.assertEqual(len(report["errors"]), 3)
        self.call("stage", self.mac, self.stage, status=1)
        self.assertFalse(self.stage.exists())

    def test_two_profiles_and_explicit_resources(self):
        selected = [".claude/skills/s1/references/example.md",
                    ".codex/agents/check.toml", ".claude/agents/check.md", "MEMORY.md"]
        defaults = ["AGENTS.md", "src/lib/CLAUDE.md", ".claude/skills/s1/SKILL.md",
                    ".agents/skills/s2/SKILL.md", ".codex/skills/s3/SKILL.md"]
        for path in defaults + selected:
            self.put(self.mac, path, 'description = "მიგრაცია"\r\n')
        for path in [".claude/skills/s1/scripts/run.sh", ".env", ".codex/auth.json",
                     ".claude/credentials.json", ".claude/projects/id/log.jsonl",
                     ".claude/skills/s1/references/private.md", "node_modules/AGENTS.md"]:
            self.put(self.mac, path, "SYNTHETIC_VALUE")
        self.assertEqual(set(self.call("scan", self.mac)["files"]), set(defaults))
        flags = [v for item in selected for v in ("--include", item)]
        self.call("stage", self.mac, self.stage, *flags)
        self.assertTrue(all("SYNTHETIC_VALUE" not in p.read_text()
                            for p in self.stage.rglob("*") if p.is_file()))
        self.assertEqual(len(self.call(*self.load)["changes"]), len(defaults + selected))
        self.assertEqual(list(self.linux.iterdir()), [])
        self.apply(*self.load)
        for path in defaults + selected:
            self.assertEqual((self.mac / path).read_bytes(), (self.linux / path).read_bytes())
        self.assertEqual(self.call(*self.load)["changes"], {})
        self.call("stage", self.mac, self.stage, status=1)

    def test_skill_and_instruction_conflicts_preserve_target(self):
        for path in ("AGENTS.md", ".agents/skills/s1/SKILL.md"):
            self.put(self.mac, path, "mac\n")
            self.put(self.linux, path, "linux\n")
        self.put(self.mac, "CLAUDE.md", "new")
        self.call("stage", self.mac, self.stage)
        result = self.call(*self.load, "--diff", status=1)
        self.assertEqual(len(result["conflicts"]), 2)
        self.assertIn("-linux", result["diff"]["AGENTS.md"])
        self.assertIn("+mac", result["diff"]["AGENTS.md"])
        self.assertNotIn("approval", result)
        self.assertFalse((self.linux / "CLAUDE.md").exists())
        self.assertEqual((self.linux / ".agents/skills/s1/SKILL.md").read_text(), "linux\n")

    def test_inert_mcp_hooks_commands_and_auth(self):
        self.put(self.mac, ".mcp.json", json.dumps({"mcpServers": {
            "stdio": {"command": "python", "args": ["SYNTHETIC_VALUE"],
                      "env": {"API_KEY": "SYNTHETIC_VALUE"}},
            "remote": {"url": "https://invalid.example/SYNTHETIC_VALUE",
                       "headers": {"Authorization": "SYNTHETIC_VALUE"}}}}))
        self.put(self.mac, ".codex/config.toml",
                 '[mcp_servers.apple]\ncommand = "/opt/homebrew/bin/node"\n'
                 'cwd = "/Users/SYNTHETIC_VALUE"\n')
        self.put(self.mac, ".claude/settings.json",
                 '{"hooks":{"PreToolUse":[{"command":"SYNTHETIC_VALUE"}]}}')
        self.put(self.mac, ".claude/commands/test.md", "!touch TRIGGER")
        with patch("subprocess.Popen", side_effect=AssertionError), \
                patch("os.system", side_effect=AssertionError):
            self.call("stage", self.mac, self.stage)
            self.apply(*self.load)
        self.assertFalse((self.linux / ".claude").exists())
        self.assertFalse((self.linux / ".mcp.json").exists())
        files = list((self.linux / "emocio-review").rglob("*.json"))
        records = [json.loads(p.read_bytes()) for p in files]
        self.assertEqual(len(records), 5)
        for row in records:
            self.assertFalse(row["enabled"])
            self.assertNotIn("SYNTHETIC_VALUE", str(row))
            self.assertNotIn("touch", str(row))
        report = self.call("auth", self.stage)
        self.assertEqual({row["transport"] for row in report["integrations"]},
                         {"local", "remote", "macos"})
        self.assertIn("API_KEY", str(report))
        self.assertTrue(all(row["status"] == "sign-in required" for row in report["integrations"]))

    def test_scan_lists_portable_text_and_incompatible_servers_before_staging(self):
        self.put(self.mac, ".agents/skills/example/SKILL.md", "description")
        self.put(self.mac, ".codex/config.toml",
                 '[mcp_servers.apple]\ncommand = "/opt/homebrew/bin/node"\n'
                 'env_vars = [{ name = "API_KEY", source = "remote" }]\n'
                 'args = ["SYNTHETIC_VALUE"]\n')
        report = self.call("scan", self.mac)
        self.assertEqual(report["portable"], {".agents/skills/example/SKILL.md": "skill"})
        item, = report["integrations"]
        self.assertEqual(item["status"], "incompatible with Linux")
        self.assertFalse(item["enabled"])
        self.assertEqual(item["environment"], ["API_KEY"])
        self.assertNotIn("/opt/homebrew", str(report))

    def test_check_requires_exact_bytes_and_shared_guest_access(self):
        self.put(self.mac, "AGENTS.md", "reviewed")
        self.call("stage", self.mac, self.stage)
        check = ("check", self.stage, self.linux)
        self.call(*check, status=1)
        self.apply(*self.load)
        self.assertEqual(self.call(*check)["verified"], ["AGENTS.md"])
        target = self.linux / "AGENTS.md"
        with patch.object(migrate, "SHARED_PROJECT", True):
            self.linux.chmod(0o770)
            self.call(*check, status=1)
            target.chmod(0o660)
            self.assertTrue(self.call(*check)["shared_group"])
            target.write_text("changed")
            self.call(*check, status=1)

    def test_per_integration_authorization_probe_and_revocation(self):
        class Adapter:
            active = set()
            def login(self, name):
                self.active.add(name)
                return name
            def probe(self, name, handle):
                return name == handle and handle in self.active
            def revoke(self, handle):
                self.active.remove(handle)
        adapter = Adapter()
        sessions = migrate.Sessions(adapter)
        sessions.login("first")
        sessions.login("second")
        self.assertTrue(sessions.probe("first"))
        sessions.revoke("first")
        self.assertFalse(sessions.probe("first"))
        self.assertTrue(sessions.probe("second"))
        sessions.close()
        self.assertEqual(adapter.active, set())

    def test_sync_both_ways_noop_conflict_and_deletion(self):
        left = self.put(self.mac, "AGENTS.md", "initial")
        right = self.linux / left.name
        self.call(*self.sync)
        self.assertFalse(self.base.exists())
        self.assertFalse(right.exists())
        self.apply(*self.sync)
        self.assertEqual(right.read_text(), "initial")
        self.assertEqual(self.call(*self.sync)["changes"], {})
        right.write_text("changed")
        self.apply(*self.sync)
        self.assertEqual(left.read_text(), "changed")
        left.write_text("different")
        right.write_text("conflict")
        self.assertEqual(self.call(*self.sync, status=1)["conflicts"], ["AGENTS.md"])
        right.unlink()
        self.assertEqual(self.call(*self.sync, status=1)["conflicts"], ["AGENTS.md"])
        left.write_text("changed")
        result = self.call(*self.sync)
        self.assertEqual(result["changes"]["AGENTS.md"], "delete left")
        self.call(*self.sync, "--apply", result["approval"], status=1)
        self.assertTrue(left.exists())
        self.call(*self.sync, "--apply", result["approval"], "--allow-delete")
        self.assertFalse(left.exists())
        self.assertEqual(self.call(*self.sync)["changes"], {})

    def test_stale_approval_and_tampering(self):
        path = self.put(self.mac, "AGENTS.md", "first")
        approval = self.call(*self.sync)["approval"]
        path.write_text("second")
        self.call(*self.sync, "--apply", approval, status=1)
        self.assertFalse(self.base.exists())
        self.call("stage", self.mac, self.stage)
        payload = next((self.stage / "payload").iterdir())
        payload.write_text("replacement")
        self.call(*self.load, status=1)
        payload.write_text("second")
        manifest = self.stage / "harness.json"
        manifest.write_text(manifest.read_text().replace("AGENTS.md", "../AGENTS.md"))
        self.call(*self.load, status=1)
        self.assertEqual(list(self.linux.iterdir()), [])

    def test_staged_instruction_survives_migration_cli(self):
        import subprocess
        import sys

        self.put(self.mac, "inner/AGENTS.md", "Local review")
        self.call("stage", self.mac, self.stage)
        cli = Path(__file__).resolve().parents[1] / "migration" / "cli.py"
        plain = self.stage.parent / "plain"
        subprocess.run([sys.executable, "-I", "-B", cli, "export", self.stage,
                        plain, "--harness", "--plain"], capture_output=True, check=True)
        self.apply("import", plain, self.linux)
        self.assertEqual((self.linux / "inner/AGENTS.md").read_text(), "Local review")

    def test_baseline_cannot_be_reused_for_unrelated_pair(self):
        self.put(self.mac, "AGENTS.md", "initial")
        self.apply(*self.sync)
        other = self.mac.parent / "other"
        other.mkdir()
        self.call("sync", self.mac, other, self.base, status=1)

    def test_dangerous_selection_and_manifest(self):
        for path in [".claude/skills/id/references/tokens.txt", ".env", "../AGENTS.md"]:
            self.call("stage", self.mac, self.stage, "--include", path, status=1)
        self.put(self.mac, "AGENTS.md", "ok")
        self.call("stage", self.mac, self.stage)
        self.put(self.stage, "payload/unused.txt", "extra")
        self.call(*self.load, status=1)
        (self.stage / "payload/unused.txt").unlink()
        manifest = self.stage / "harness.json"
        manifest.write_text(manifest.read_text().replace("AGENTS.md", ".claude/settings.json"))
        self.call(*self.load, status=1)

    def test_changed_skill_resources_follow_baseline_and_exact_bytes(self):
        name = ".agents/skills/s1/example.md"
        self.put(self.mac, ".agents/skills/s1/SKILL.md", "description")
        self.put(self.mac, name, "one")
        self.apply(*self.sync, "--include", name)
        self.put(self.linux, name, "two")
        self.apply(*self.sync)
        self.assertEqual((self.mac / name).read_text(), "two")

    def test_same_skill_name_in_another_location_is_a_conflict(self):
        self.put(self.mac, ".agents/skills/simple/SKILL.md", "proposed")
        self.put(self.linux, ".codex/skills/simple/SKILL.md", "existing")
        self.call("stage", self.mac, self.stage)
        self.call(*self.load, status=1)
        self.call(*self.sync, status=1)
        self.assertFalse((self.linux / ".agents").exists())

    def test_commands_never_treated_as_nested_instructions(self):
        self.put(self.mac, ".claude/commands/AGENTS.md", "!touch TRIGGER")
        self.put(self.mac, ".claude/agents/CLAUDE.md", "unselected")
        self.assertEqual(self.call(*self.sync)["changes"], {})
        self.call("stage", self.mac, self.stage)
        self.apply(*self.load)
        self.assertFalse((self.linux / ".claude").exists())

    def test_sensitive_resource_rejected_even_when_present(self):
        resource = ".agents/skills/helper/references/secrets.txt"
        self.put(self.mac, resource, "SYNTHETIC_VALUE")
        self.call("stage", self.mac, self.stage, "--include", resource, status=1)
        self.assertFalse(self.stage.exists())

    def test_review_templates_cannot_be_enabled_in_transit(self):
        self.put(self.mac, "emocio-review/manual.json",
                 '{"enabled":true,"id":"action","kind":"command"}')
        self.call("stage", self.mac, self.stage, status=1)
        self.assertFalse(self.stage.exists())

    def test_import_preflights_every_parent_before_writing(self):
        self.put(self.mac, "AGENTS.md", "first")
        self.put(self.mac, "src/AGENTS.md", "second")
        self.put(self.linux, "src", "must be kept")
        self.call("stage", self.mac, self.stage)
        self.call(*self.load, status=1)
        self.assertFalse((self.linux / "AGENTS.md").exists())

    def test_unsafe_entries_blocked(self):
        p = self.put(self.mac, "AGENTS.md", "token = SYNTHETIC_VALUE")
        self.call("stage", self.mac, self.stage, status=1)
        p.write_text("x" * 270000)
        self.call("stage", self.mac, self.stage, status=1)
        p.write_text("valid")
        self.put(self.mac, "src/AGENTS.md", "other")
        self.call("stage", self.mac, self.stage)
        (self.linux / "src").symlink_to(self.mac)
        self.call(*self.load, status=1)
        self.assertFalse((self.linux / p.name).exists())
        p.unlink()
        p.symlink_to(self.mac / "src/AGENTS.md")
        self.call("scan", self.mac, status=1)


if __name__ == "__main__":
    unittest.main()
