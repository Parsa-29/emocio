"""Exercise the guest CLI against disposable source files only."""
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import devtools


class Environment(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.project = Path(tmp.name)

    def cli(self, *args, ok=True):
        cmd = [sys.executable, "-I", "-S", "-B", devtools.__file__, *args]
        result = subprocess.run(cmd, cwd=self.project, text=True, capture_output=True, timeout=5)
        self.assertEqual(result.returncode == 0, ok, result.stdout + result.stderr)
        self.assertNotIn("PRIVATE_VALUE", result.stdout + result.stderr)
        self.assertFalse((self.project / "executed").exists())
        return json.loads(result.stdout)

    def put(self, name, text):
        (self.project / name).write_text(text)

    def test_starter_verifies_source_without_running(self):
        self.put("sample.py", "open('executed','w').close()")
        self.put("check.py", "raise Exception('PRIVATE_VALUE')")
        result = self.cli("verify")
        self.assertEqual(result["checked"], ["check.py", "sample.py"])
        self.assertEqual(result["required"], ["python3"])
        self.put("check.py", "PRIVATE_VALUE = (")
        self.assertIn("check.py", str(self.cli("verify", ok=False)["blockers"]))

    def test_report_handles_multiple_languages_and_conflicts(self):
        self.put("package.json", '{"scripts":{"install":"touch executed"}}')
        self.put("package-lock.json", "{}")
        self.put("pnpm-lock.yaml", "")
        self.put("go.mod", "module demo")
        self.put("Cargo.toml", "[package]")
        self.put("pyproject.toml", "[project]")
        self.put("uv.lock", "")
        self.put("compose.yaml", "services: {}")
        with patch("shutil.which", return_value=None):
            result = devtools.inspect_project(self.project)
        self.assertIn("conflicting JS lockfiles", result["blockers"])
        self.assertIn("emocio install nodejs --confirm", result["steps"])
        self.assertIn("emocio install go --confirm", result["steps"])
        self.assertIn("emocio install uv --confirm", result["steps"])
        self.assertIn("cargo", result["required"])
        self.assertIn("Docker Compose requires manual setup", result["blockers"])
        self.cli("restore", "--confirm", ok=False)

    def test_manifest_and_link_refusals(self):
        self.put("package.json", '{"scripts":"PRIVATE_VALUE"')
        result = self.cli("verify", ok=False)
        self.assertIn("package.json", str(result["blockers"]))
        (self.project / "sample.py").symlink_to(self.project / "package.json")
        self.assertIn("sample.py", str(self.cli("verify", ok=False)["blockers"]))

    def test_explicit_review_before_restore_no_execution_on_host(self):
        self.put("package.json", '{"name":"demo"}')
        self.put("package-lock.json", '{"lockfileVersion":3,"packages":{}}')
        self.cli("restore", ok=False)
        self.cli("restore", "--confirm", ok=False)
        with patch("shutil.which", side_effect=lambda name: "/usr/bin/" + name):
            result = devtools.inspect_project(self.project)
            self.assertEqual(result["restore"], ["npm"])
            with patch.object(devtools, "is_project_user", return_value=True), \
                    patch("subprocess.run") as run:
                devtools.restore(result, self.project)
                argv = run.call_args.args[0]
                self.assertIn("--ignore-scripts", argv)
                self.assertEqual(argv[:2], ["npm", "ci"])
                self.assertTrue(run.call_args.kwargs["check"])
            self.put(".npmrc", "PRIVATE_VALUE")
            self.assertIn(".npmrc", str(devtools.inspect_project(self.project)["blockers"]))

    def test_restore_protects_existing_dependencies_and_local_sources(self):
        self.put("package.json", '{"name":"demo"}')
        self.put("package-lock.json", '{"lockfileVersion":3,"packages":{"node_modules/pkg":{"resolved":"file:../pkg"}}}')
        self.assertIn("package-lock.json", str(self.cli()["blockers"]))
        self.put("package-lock.json", '{"lockfileVersion":3,"packages":{}}')
        (self.project / "node_modules").mkdir()
        self.assertFalse(self.cli()["restore"])
        self.put("pyproject.toml", "[project]")
        self.put("uv.lock", '[[package]]\nsource = {git = "PRIVATE_VALUE"}')
        self.assertIn("uv.lock", str(self.cli()["blockers"]))

    def test_web_template_no_overwrite(self):
        self.cli("init", "web", ok=False)
        self.assertEqual(list(self.project.iterdir()), [])
        (self.project / ".git").mkdir()
        self.cli("init", "web", "--confirm")
        html = (self.project / "index.html").read_text()
        self.assertIn("Emocio", html)
        self.assertNotIn("<script", html)
        self.assertIn("index.html", self.cli("verify")["checked"])
        self.put("index.html", "Keep")
        self.cli("init", "web", "--confirm", ok=False)
        self.assertEqual((self.project / "index.html").read_text(), "Keep")
