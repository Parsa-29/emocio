"""Local migration tests. All repositories, inputs and credentials are synthetic."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile


CLI = Path(__file__).with_name("cli.py").resolve()
ENV = {"PATH": os.environ["PATH"], "GIT_CONFIG_GLOBAL": os.devnull,
       "GIT_CONFIG_NOSYSTEM": "1", "GIT_ALLOW_PROTOCOL": ""}


def git(folder, *args):
    return subprocess.check_output(
        ["git", "-c", "user.name=Fixture", "-c", "user.email=test@example.invalid",
         "-c", "core.hooksPath=/dev/null", *args], cwd=folder, env=ENV)


class Migration(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.project = self.root / "demo"
        self.project.mkdir()
        self.archive = self.root / "demo.zip"
        self.out = self.root / "new"
        self.source = self.project / "source.py"
        self.source.write_bytes(b"version = 1\n")

    def cli(self, *args, fail=False, timeout=10):
        proc = subprocess.run([sys.executable, "-I", "-B", CLI, *args], cwd=self.root,
                              env=ENV, capture_output=True, timeout=timeout)
        self.assertEqual(proc.returncode, 1 if fail else 0, proc.stderr)
        self.assertNotIn(b"fixture-private", proc.stdout + proc.stderr)
        if fail:
            self.assertFalse(proc.stdout)
            self.assertNotIn(b"Traceback", proc.stderr)
            return proc.stderr
        return json.loads(proc.stdout)

    def test_scan_skips_links_dot_folders_caches(self):
        for name in ("demo", ".hidden", "node_modules", "build"):
            (self.root / name / ".git").mkdir(parents=True)
        (self.root / "other").symlink_to(self.project)
        self.assertEqual(self.cli("scan", self.root)["projects"], ["demo"])
        self.cli("scan", self.root / "other", fail=True)

    def test_readonly_plan_redacts_and_reports(self):
        for name, data in {".env.local": b"export API_KEY=fixture-private\n",
                           "credentials.json": b"fixture-private",
                           "package-lock.json": b"{}", "addon.node": b"\0",
                           "test": b"\xcf\xfa\xed\xfe", "script.sh": b"#!/bin/sh\ntouch BAD"}.items():
            (self.project / name).write_bytes(data)
        before = set(self.project.iterdir())
        info = self.cli("plan", self.project)
        self.assertEqual(before, set(self.project.iterdir()))
        self.assertEqual(info["environment"], ["API_KEY"])
        self.assertEqual(info["files"]["source.py"], self.source.stat().st_size)
        self.assertEqual(info["bytes"], sum(info["files"].values()))
        self.assertTrue(info["reinstall"])
        self.assertTrue(info["incompatible"])
        self.assertTrue(info["authorization"])
        self.assertFalse((self.project / "BAD").exists())

    def test_plain_only_selected_and_no_clobber(self):
        (self.project / "src").mkdir()
        (self.project / "src/index.js").write_text("hello")
        args = ("export", self.project, self.out, "--file", "src/index.js", "--plain")
        self.cli(*args)
        self.assertEqual((self.out / "src/index.js").read_text(), "hello")
        self.assertFalse((self.out / "source.py").exists())
        self.cli(*args, fail=True)
        self.cli("export", self.project, self.archive, fail=True)

    def test_plain_denies_links_caches_profiles_and_hidden_secrets(self):
        (self.project / "link").symlink_to(self.root)
        (self.root / "outside").write_text("fixture-private")
        os.link(self.root / "outside", self.project / "alias")
        for name in ("../outside", "link/outside", "alias", "/absolute", ".git/config",
                     ".env", ".claude/config", ".mcp.json", "venv/foo", "node_modules/foo",
                     "secrets.json", "Cookies", "id_rsa", "app.exe", "content.txt"):
            with self.subTest(name=name):
                if not name.startswith(("/", "..", "link")) and name != "alias":
                    path = self.project / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text("API_KEY=fixture-private")
                self.cli("export", self.project, self.out, "--plain", "--file", name, fail=True)
                self.assertFalse(self.out.exists())

    def test_rejects_credential_patterns_and_redacts_paths(self):
        for data in ("Authorization: Bearer fixture-private", "token=fixture-private",
                     "https://example.invalid/?token=fixture-private", "COOKIE=fixture-private"):
            with self.subTest(text=data[:5]):
                self.source.write_text(data)
                self.cli("export", self.project, self.out, "--file", "source.py", fail=True)
        (self.project / "github_pat_fixture-private.so").write_bytes(b"\x00")
        self.cli("plan", self.project)

    def test_rejects_colliding_parent_and_export_inside_source(self):
        (self.project / "src").mkdir()
        (self.project / "src/a").write_text("one")
        (self.project / "SRC").mkdir(exist_ok=True)
        (self.project / "SRC/b").write_text("two")
        self.cli("export", self.project, self.out, "--file", "src/a", "--file", "SRC/b", fail=True)
        self.cli("export", self.project, self.project / "nested", "--file", "source.py", fail=True)

    def test_worktree_marker_is_never_followed(self):
        (self.project / ".git").write_text("gitdir: /no/such/path")
        self.assertEqual(self.cli("scan", self.root)["projects"], ["demo"])
        self.cli("export", self.project, self.archive, "--git-state", "--file", "source.py", fail=True)

    def test_workspace_one_review_separates_project_skills_and_disabled_mcp(self):
        skill = self.project / ".agents/skills/write"
        (skill / "references").mkdir(parents=True)
        (skill / "SKILL.md").write_text("[guide](references/demo.md)")
        (skill / "references/demo.md").write_text("Use examples.")
        (self.project / "AGENTS.md").write_text("Review changes.")
        (self.project / ".mcp.json").write_text(json.dumps({"mcpServers": {
            "demo": {"command": "npx", "args": ["fixture-private"], "env": {"FOO": "fixture-private"}}
        }}))
        for name in [".env", "MEMORY.md", "secrets.json", "mcp.json", "session.log", ".claude.json"]:
            (self.project / name).write_text("fixture-private")
        args = ("workspace", self.project, self.out)
        preview = self.cli(*args)
        self.assertFalse(self.out.exists())
        self.assertEqual(list(preview["files"]), ["source.py"])
        self.assertEqual(preview["assistant"]["integrations"][0]["enabled"], False)
        self.assertEqual(preview["assistant"]["integrations"][0]["environment"], ["FOO"])
        result = self.cli(*args, "--approve", preview["approval"])
        self.assertTrue(result["staged"])
        self.assertEqual((self.out / "project/source.py").read_bytes(), self.source.read_bytes())
        self.assertEqual(json.loads((self.out / "workspace.json").read_bytes()),
                         {"version": 1, "project": preview["sha256"], "assistant": preview["assistant"]["sha256"]})
        self.assertNotIn(b"fixture-private", b"".join(p.read_bytes() for p in self.out.rglob("*") if p.is_file()))
        check = self.cli("export", self.out / "assistant", self.root / "check", "--plain", "--harness")
        self.assertEqual(check["sha256"], preview["assistant"]["sha256"])
        names = json.loads((self.out / "assistant/harness.json").read_bytes())["files"]
        self.assertIn("AGENTS.md", names)
        self.assertIn(".agents/skills/write/references/demo.md", names)
        self.assertTrue(any(name.startswith("emocio-review/mcp-") for name in names))
        self.cli(*args, "--approve", preview["approval"], fail=True)

    def test_workspace_rejects_stale_or_invalid_skills_without_partial_output(self):
        args = ("workspace", self.project, self.out)
        skill = self.project / "skills/verify"
        skill.mkdir(parents=True)
        source = skill / "SKILL.md"
        source.write_text("Check first")
        preview = self.cli(*args)
        source.write_text("Changed")
        self.cli(*args, "--approve", preview["approval"], fail=True)
        source.write_text("token=fixture-private")
        self.cli(*args, fail=True)
        source.unlink()
        source.symlink_to(self.source)
        self.cli(*args, fail=True)
        self.assertFalse(self.out.exists())

    def test_workspace_interactive_review_requires_explicit_consent(self):
        args = [sys.executable, "-I", "-B", CLI, "workspace", self.project, self.out, "--review"]
        for reply in (b"n\n", b"yes\n"):
            proc = subprocess.run(args, input=reply, capture_output=True, env=ENV, timeout=10)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertIn(b"source.py", proc.stderr)
            self.assertEqual(self.out.exists(), reply == b"yes\n")

    def test_workspace_can_stage_without_assistant_files(self):
        args = ("workspace", self.project, self.out)
        preview = self.cli(*args)
        self.assertIsNone(preview["assistant"])
        self.cli(*args, "--approve", preview["approval"])
        self.assertEqual({p.name for p in self.out.iterdir()}, {"project", "workspace.json"})

    def test_migrate_reports_receiver_exclusions_and_honors_guest_hash(self):
        (self.project / "auth.js").write_text("login code")
        args = ("migrate", self.project, self.out, "--include", ".")
        preview = self.cli(*args)
        self.assertEqual(set(preview["files"]), {"source.py"})
        self.assertEqual(preview["skipped"]["Android transfer policy"], 1)
        canonical = b'[["source.py","dmVyc2lvbiA9IDEK"]]'
        self.assertEqual(preview["sha256"], hashlib.sha256(canonical).hexdigest())

    def test_migrate_reviewed_tree_at_scale(self):
        src = self.project / "src"
        src.mkdir()
        for i in range(1100):
            (src / f"test{i}.py").write_bytes(b"# module\n" * 450)
        (self.project / "package.json").write_text("{}")
        (src / "hidden").write_text("token=fixture-private")
        (src / "loop").symlink_to(self.root)
        args = ("migrate", self.project, self.out, "--include", "src", "--include", "package.json")
        review = self.cli(*args, timeout=60)
        self.assertEqual(len(review["files"]), 1101)
        self.assertGreater(review["bytes"], 4*1024*1024)
        self.assertNotIn("source.py", review["files"])
        self.assertIn("Node.js", review["reinstall"])
        self.assertFalse(self.out.exists())
        result = self.cli(*args, "--approve", review["approval"], timeout=60)
        self.assertEqual(result["sha256"], review["sha256"])
        self.assertEqual(len(list(self.out.rglob("*.py"))),1100)
        self.assertEqual((self.out / "src/test0.py").read_bytes(), (src / "test0.py").read_bytes())
        self.assertFalse((self.out/"src/hidden").exists())
        self.assertFalse((self.out/"src/loop").exists())

    def test_migrate_binds_destination_and_explicit_selection(self):
        args = ("migrate", self.project, self.out)
        for name in ("../demo", "missing", "src//x", "source"):
            self.cli(*args, "--include", name, fail=True)
        pin = self.cli(*args, "--include", ".")["approval"]
        self.cli("migrate", self.project, self.archive, "--include", ".", "--approve", pin, fail=True)
        self.assertFalse(self.archive.exists())
        self.source.write_text("version = 2")
        self.cli(*args, "--include", ".", "--approve", pin, fail=True)
        self.assertFalse(self.out.exists())

    def test_browser_limits(self):
        self.source.write_bytes(b"X" * (1024 * 1024 + 1))
        self.cli("export", self.project, self.out, "--plain", "--file", "source.py", fail=True)
        self.assertFalse(self.out.exists())

    def test_harness_only_stage(self):
        (self.project / "payload").mkdir()
        sha = hashlib.sha256(b"handbook").hexdigest()
        (self.project / "harness.json").write_text(json.dumps({"version": 1, "files": {"AGENTS.md": sha}}))
        name = "payload/" + sha + ".txt"
        (self.project / name).write_text("handbook")
        self.cli("export", self.project, self.out, "--plain", "--harness", fail=True)
        self.source.unlink()
        self.cli("export", self.project, self.out, "--plain", "--harness")
        (self.project / name).write_text("tampered")
        self.cli("export", self.project, self.archive, "--harness", fail=True)
        self.assertEqual((self.out / name).read_text(), "handbook")
        self.assertFalse((self.out / "source.py").exists())

    def export(self, *args):
        data = self.cli("export", self.project, self.archive, "--file", "source.py", *args)
        digest = hashlib.sha256(self.archive.read_bytes()).hexdigest()
        self.assertEqual(data["sha256"], digest)
        return digest

    def test_archive_verify_import_roundtrip_and_tamper(self):
        (self.project / ".env").write_text("API_KEY=fixture-private")
        digest = self.export()
        self.assertNotIn(b"fixture-private", self.archive.read_bytes())
        self.assertEqual(self.cli("verify", self.archive, "--sha256", digest)["files"], ["source.py"])
        args = ("import", self.archive, self.out, "--sha256", digest)
        self.cli(*args)
        self.assertEqual(self.source.read_bytes(), (self.out / "source.py").read_bytes())
        self.assertFalse((self.out / ".git").exists())
        self.cli(*args, fail=True)
        self.archive.write_bytes(self.archive.read_bytes() + b"changed")
        self.cli("import", self.archive, self.root / "bad", "--sha256", digest, fail=True)
        self.assertFalse((self.root / "bad").exists())

    def test_reject_zip_invalid_paths_case_duplicates_and_oversize(self):
        for name in ("work/../outside", "work/Source.py", "work/.env", "work/z"):
            with self.subTest(name=name):
                self.export()
                with zipfile.ZipFile(self.archive, "a") as z:
                    z.writestr(name, b"x" * (1024 * 1024 + 1 if name.endswith("/z") else 2))
                digest = hashlib.sha256(self.archive.read_bytes()).hexdigest()
                self.cli("import", self.archive, self.out, "--sha256", digest, fail=True)
                self.assertFalse(self.out.exists())
                self.archive.unlink()

    def test_git_layers_preserve_changes_no_history_or_hooks(self):
        git(self.project, "init", "-q", "--template=")
        (self.project / "gone").write_text("delete")
        (self.project / "removed").write_text("staged deletion")
        git(self.project, "add", ".")
        git(self.project, "commit", "-qm", "fixture-private")
        self.source.write_text("stage")
        git(self.project, "add", "source.py")
        self.source.write_text("working")
        (self.project / "gone").unlink()
        git(self.project, "rm", "-q", "removed")
        (self.project / "chosen").write_text("untracked")
        (self.project / "ignored").write_text("fixture-private")
        marker = self.project / "marker"
        hook = self.project / "watch"
        hook.write_text("#!/bin/sh\ntouch marker\n")
        hook.chmod(0o700)
        git(self.project, "config", "core.fsmonitor", str(hook))
        digest = self.export("--git-state", "--file", "gone", "--file", "removed", "--file", "chosen")
        info = self.cli("export", self.project, self.root / "plain", "--plain", "--compare-git",
                        "--file", "source.py")
        self.assertEqual(info["git_hashes"]["source.py"], {
            layer: hashlib.sha256(value).hexdigest() for layer, value in
            (("head", b"version = 1\n"), ("index", b"stage"), ("work", b"working"))})
        self.assertFalse(marker.exists())
        self.assertNotIn(b"fixture-private", self.archive.read_bytes())
        self.cli("import", self.archive, self.out, "--sha256", digest)
        self.assertEqual(git(self.out, "show", "HEAD:source.py"), b"version = 1\n")
        self.assertEqual(git(self.out, "show", ":source.py"), b"stage")
        self.assertEqual((self.out / "source.py").read_bytes(), b"working")
        self.assertEqual(git(self.out, "status", "--short").splitlines(),
                         [b" D gone", b"D  removed", b"MM source.py", b"?? chosen"])
        self.assertEqual(git(self.out, "remote"), b"")
        self.assertFalse((self.out / "ignored").exists())

    def test_transfer_resume_skips_valid_replaces_damaged_refuses_different(self):
        self.source.write_bytes(b"A" * 140000)
        digest = self.export()
        args = ("transfer", self.archive, self.out, "--sha256", digest)
        first = self.cli(*args, "--max-chunks", "2")
        self.assertFalse(first["complete"])
        self.assertFalse(self.out.exists())
        part = Path(first["cache"]) / "0"
        part.write_bytes(b"X" * 65537)
        self.cli("transfer", self.archive, self.out, "--sha256", "0" * 64, fail=True)
        final = self.cli(*args)
        self.assertTrue(final["complete"])
        self.assertEqual(final["reused"], 1)
        self.assertEqual(self.out.read_bytes(), self.archive.read_bytes())
        self.cli(*args, fail=True)

    def test_local_demo_roundtrip_after_edit(self):
        demo = self.root / "synthetic"
        self.cli("demo", "init", demo)
        files = ["--file", "sample.py", "--file", "check.py"]
        outbound = self.cli("export", demo, self.archive, *files)
        self.cli("import", self.archive, self.out, "--sha256", outbound["sha256"])
        self.cli("demo", "validate", self.out, "--approve")
        (self.out / "sample.py").write_bytes((self.out / "sample.py").read_bytes() + b"# reviewed\n")
        returned = self.root / "returned.zip"
        incoming = self.cli("export", self.out, returned, *files)
        restored = self.root / "mac"
        self.cli("import", returned, restored, "--sha256", incoming["sha256"])
        self.assertEqual((restored / "check.py").read_bytes(), (demo / "check.py").read_bytes())
        self.assertEqual((restored / "sample.py").read_bytes(), (demo / "sample.py").read_bytes() + b"# reviewed\n")

    def test_demo_requires_exact_review(self):
        demo = self.root / "synthetic"
        self.cli("demo", "init", demo)
        self.cli("demo", "validate", demo, fail=True)
        report = self.cli("demo", "validate", demo, "--approve")
        self.assertEqual(report["steps"], ["install", "build", "test"])
        (demo / "sample.py").write_text("raise RuntimeError('fixture-private')")
        self.assertIn(b"review", self.cli("demo", "validate", demo, "--approve", fail=True))

    def test_synthetic_vault_encryption_restore_tamper_delete(self):
        info = self.cli("vault-demo")
        self.assertTrue(info["encrypted"] and info["restored"] and info["deleted"])
        self.assertTrue(info["tamper_rejected"])


if __name__ == "__main__":
    unittest.main()
