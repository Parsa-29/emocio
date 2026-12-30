"""Local end-to-end fixtures for the guest, inbox and host migration helper."""
import base64
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

import project_sync
import terminal

HERE = Path(__file__).resolve().parent
TOOLS = HERE.parents[1] / "tools"
CLI = TOOLS / "migration/cli.py"
HARNESS = TOOLS / "harness/migrate.py"


class PortableTests(unittest.TestCase):
    def setUp(self):
        self.home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.host = self.home / "host"
        self.guest = self.home / "demo"
        self.inbox = self.home / "incoming"
        self.guest.mkdir()
        self.host.mkdir()
        runtime = self.home / "runtime"
        runtime.mkdir()
        for script in ("portable.py", "project_sync.py"):
            shutil.copyfile(HERE / script, runtime / script)
        shutil.copyfile(HARNESS, runtime / "harness.py")
        self.runner = runtime / "run.py"
        self.runner.write_text(
            'import sys, pathlib\nsys.path.insert(0, str(pathlib.Path(__file__).parent))\n'
            'import portable\nportable.main(sys.argv[1:], pathlib.Path("../incoming"))\n'
        )

    def invoke(self, script, *args, reject=False):
        result = subprocess.run([sys.executable, "-I", "-B", "-S", script, *args],
                                cwd=self.guest, capture_output=True, timeout=10)
        self.assertEqual(result.returncode, int(reject), result.stderr)
        self.assertNotIn(b"fixture-private", result.stdout + result.stderr)
        self.assertNotIn(b"Traceback", result.stderr)
        if reject:
            self.assertFalse(result.stdout)
            return
        return json.loads(result.stdout.split(b"\x1b")[0])

    def command(self, *args, **kwargs):
        return self.invoke(self.runner, *args, **kwargs)

    def upload(self, stage):
        wire = project_sync.encode({str(p.relative_to(stage)): p.read_bytes()
                                    for p in stage.rglob("*") if p.is_file()}, upload=True)
        terminal.Inbox(self.home).stage(json.loads(wire))
        return hashlib.sha256(wire).hexdigest()

    def test_harness_requires_fresh_review_and_disables_mcp(self):
        skill = ".claude/skills/demo/SKILL.md"
        (self.host / skill).parent.mkdir(parents=True)
        (self.host / skill).write_text("Review only")
        (self.host / ".mcp.json").write_text(json.dumps({
            "mcpServers": {"demo": {"command": "npx", "env": {"EXAMPLE": "fixture-private"}}}
        }))
        stage = self.home / "stage"
        self.invoke(HARNESS, "stage", self.host, stage)
        self.upload(stage)
        review = self.command("harness")
        self.assertFalse(review["integrations"][0]["enabled"])
        self.assertFalse((self.guest / skill).exists())
        self.command("harness", "--approve", "stale", reject=True)
        result = self.command("harness", "--approve", review["approval"])
        self.assertEqual(result["applied"], 2)
        self.assertEqual((self.guest / skill).read_text(), "Review only")
        self.assertFalse((self.guest / ".mcp.json").exists())
        (self.guest / skill).write_text("Changed")
        self.assertIn(skill, self.command("harness")["conflicts"])
        self.command("harness", "--approve", review["approval"], reject=True)
        self.assertEqual((self.guest / skill).read_text(), "Changed")

    def test_backup_harness_round_trip_as_separate_inert_stage(self):
        skill = self.guest / ".agents/skills/demo/SKILL.md"
        skill.parent.mkdir(parents=True)
        skill.write_text("review")
        (self.guest / ".mcp.json").write_text(json.dumps({
            "mcpServers": {"demo": {"command": "npx", "env": {"EXAMPLE": "fixture-private"}}}
        }))
        plan = self.command("backup", "--harness")
        self.assertIn(".agents/skills/demo/SKILL.md", plan["destinations"])
        wire = subprocess.check_output([sys.executable, "-I", "-S", "-B", self.runner, "backup",
                                        "--harness", "--approve", plan["approval"]], cwd=self.guest)
        self.assertNotIn(b"fixture-private", wire)
        snap = self.home / "snap.json"
        snap.write_bytes(wire.split(b"\x1b]7717;")[1].split(b";")[1].split(b"\x07")[0])
        stage = self.home / "new"
        self.invoke(CLI, "restore", snap, stage, "--sha256", plan["sha256"])
        report = self.invoke(HARNESS, "compatibility", stage)
        self.assertFalse(report["integrations"][0]["enabled"])
        self.assertEqual(len(report["skills"]), 1)

    def test_backup_restore_pinned_safe_content(self):
        (self.guest / "data").write_text("demo")
        (self.guest / ".env").write_text("fixture-private")
        (self.guest / "a").write_text("token=fixture-private")
        (self.guest / "link").symlink_to("data")
        (self.guest / "server.log").write_text("fixture-private")
        (self.guest / "prod.env.local").write_text("fixture-private")
        (self.guest / "dsn").write_text("postgres://db:fixture-private@db.invalid")
        plan = self.command("backup")
        self.assertEqual(list(plan["files"]), ["data"])
        self.assertEqual(plan["excluded"], 6)
        result = subprocess.check_output([sys.executable, "-I", "-S", "-B", self.runner,
                                         "backup", "--approve", plan["approval"]], cwd=self.guest)
        pin, raw = result.split(b"\x1b]7717;")[1].split(b"\x07")[0].split(b";", 1)
        self.assertEqual(pin.decode(), plan["sha256"])
        snap = self.home / "snap.json"
        snap.write_bytes(raw)
        args = ("restore", snap, self.home / "restored", "--sha256")
        self.invoke(CLI, *args, "invalid", reject=True)
        report = self.invoke(CLI, *args, pin.decode())
        self.assertEqual(self.upload(self.home / "restored"), report["sha256"])
        self.assertEqual((self.inbox / "data").read_text(), "demo")
        self.assertEqual((self.home / "restored/data").stat().st_mode & 0o111, 0)
        self.invoke(CLI, *args, pin.decode(), reject=True)
        (self.guest / "data").write_text("changed")
        self.command("backup", "--approve", plan["approval"], reject=True)

    def test_restore_refuses_deletions_duplicates_secrets_and_links(self):
        for rows in ([["a", None]], [["a", ""], ["a", ""]], [[".env", ""]],
                     [["f", "dG9rZW49ZmFrZQ=="]], [["../a", ""]], [["a", ""], ["A/b", ""]]):
            snap = self.home / "snap"
            snap.write_text(json.dumps(rows, separators=(",", ":")))
            self.invoke(CLI, "restore", snap, self.home / "out", "--sha256",
                        hashlib.sha256(snap.read_bytes()).hexdigest(), reject=True)
            self.assertFalse((self.home / "out").exists())

    def test_host_refuses_dotenv_variants_and_database_credentials(self):
        for path, text in (("prod.env.local", "DB_HOST=fixture-private"),
                           ("settings", "postgresql://account:fixture-private@db.invalid")):
            with self.subTest(path=path):
                target = self.home / ("out-" + path)
                snap = self.home / "snapshot.json"
                with self.assertRaises(ValueError):
                    project_sync.encode({path: text.encode()})
                # Independent inbound fixture, even if the sender refuses to produce it.
                snap.write_bytes(json.dumps([[path, base64.b64encode(text.encode()).decode()]],
                                            separators=(",", ":")).encode())
                (self.host / path).write_text(text)
                self.invoke(CLI, "restore", snap, target, "--sha256",
                            hashlib.sha256(snap.read_bytes()).hexdigest(), reject=True)
                self.invoke(CLI, "export", self.host, target, "--plain",
                            "--file", path, reject=True)
                self.assertFalse((target).exists())

    def prepare_sync(self, delete=False):
        base, merged = self.home / "base", self.home / "merged"
        base.mkdir()
        for root in (base, self.host, self.guest):
            for name in ["mobile", "local", "other"]:
                (root / name).write_text("same")
        (self.guest / "mobile").write_text("Linux")
        (self.host / "local").write_text("Mac")
        if delete:
            (self.host / "other").unlink()
        wire = project_sync.encode({p.name: p.read_bytes() for p in self.guest.iterdir()})
        snap = self.home / "snapshot"
        snap.write_bytes(wire)
        device = self.home / "device"
        args = ("sync", self.host, merged, "--base", base, "--snapshot", snap,
                "--sha256", hashlib.sha256(wire).hexdigest(), "--device", device)
        review = self.invoke(CLI, *args)
        self.assertFalse(device.exists())
        self.invoke(CLI, *args, "--approve", review["approval"])
        self.assertEqual(self.upload(device), review["device_sha256"])
        self.assertEqual((merged / "mobile").read_text(), "Linux")
        self.assertEqual((merged / "local").read_text(), "Mac")
        return self.command("sync")["approval"]

    def test_sync_updates_after_review_only_and_checks_second_side(self):
        approval = self.prepare_sync()
        self.assertEqual((self.guest / "local").read_text(), "same")
        self.command("sync", "--approve", approval)
        self.assertEqual((self.guest / "local").read_text(), "Mac")
        self.assertEqual((self.guest / "mobile").read_text(), "Linux")
        self.command("sync", "--approve", approval, reject=True)

    def test_sync_preserves_only_existing_user_and_group_execute_bits(self):
        # This synthetic guest exercises the shared-project policy used by project-user.py.
        self.runner.write_text(self.runner.read_text().replace(
            "import portable", "import portable\nportable.harness.SHARED_PROJECT = True"))
        approval = self.prepare_sync()
        local = self.guest / "local"
        for mode in (0o751, 0o740, 0o650, 0o644):
            with self.subTest(mode=oct(mode)):
                local.write_text("same")
                local.chmod(mode)
                self.command("sync", "--approve", approval)
                self.assertEqual(local.stat().st_mode & 0o7777, 0o660 | (mode & 0o110))
                self.assertEqual(local.read_text(), "Mac")

    def test_sync_stale_unedited_file_blocks_whole_update(self):
        approval = self.prepare_sync()
        (self.guest / "other").write_text("unexpected")
        self.assertIn("other", self.command("sync")["conflicts"])
        self.command("sync", "--approve", approval, reject=True)
        self.assertEqual((self.guest / "local").read_text(), "same")

    def test_sync_requires_explicit_delete(self):
        approval = self.prepare_sync(delete=True)
        self.command("sync", "--approve", approval, reject=True)
        self.assertTrue((self.guest / "other").exists())
        self.assertEqual((self.guest / "local").read_text(), "same")
        self.command("sync", "--approve", approval, "--allow-delete")
        self.assertFalse((self.guest / "other").exists())

    def test_sync_refuses_links_and_modified_payload(self):
        approval = self.prepare_sync()
        local = self.guest / "local"
        local.unlink()
        local.symlink_to(self.host / "other")
        self.command("sync", "--approve", approval, reject=True)
        self.assertEqual((self.host / "other").read_text(), "same")
        local.unlink()
        local.write_text("same")
        next((self.inbox / "payload").iterdir()).write_text("damage")
        self.command("sync", "--approve", approval, reject=True)
        self.assertEqual(local.read_text(), "same")
