"""Run the actual guest project CLI on synthetic, network-free checkouts."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest

CLI = Path(__file__).with_name("emocio")


class Projects(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.base = Path(folder.name)
        self.project = self.base / "demo"
        self.env = dict(PATH=os.environ['PATH'], HOME=folder.name, AC_PROJECTS=folder.name,
                        GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull)

    def ac(self, *args, success=True):
        cmd = subprocess.run(['sh', CLI, *args], env=self.env, text=True, capture_output=True, timeout=10)
        self.assertEqual(cmd.returncode == 0, success, cmd.stdout+cmd.stderr)
        return cmd.stdout

    def test_prepare_is_idempotent_and_respects_active(self):
        self.ac("prepare")
        self.assertEqual(self.ac("where").strip(),str(self.base/"starter"))
        self.assertIn("sample.py",self.ac("diff") + " ".join(p.name for p in (self.base/"starter").iterdir()))
        (self.base/"starter"/"sample.py").write_text("edited")
        self.ac("new","other")
        self.ac("prepare")
        self.assertEqual(self.ac("where").strip(),str(self.base/"other"))
        self.assertEqual((self.base/"starter"/"sample.py").read_text(),"edited")
        self.ac("pair","claude",success=False)
        self.ac("container",success=False)

    def test_cli_present(self):
        self.assertTrue(CLI.is_file())

    def test_lifecycle(self):
        self.ac("new","demo")
        self.ac("new","demo",success=False)
        self.assertIn("demo",self.ac("list"))
        self.assertIn("demo",self.ac("where"))
        self.ac("new","other")
        self.ac("use","demo")
        self.assertIn("demo",self.ac("where"))
        for name in ("", ".","..","../../outside","bad x","-o","a;b","a/b"):
            self.ac("new",name,success=False)
        (self.base/"sym").symlink_to(self.project)
        self.ac("use","sym",success=False)
        self.ac("clone","https://token@github.com/fake/test",success=False)

    def test_git(self):
        self.ac("new","demo")
        f = self.project / "test"
        f.write_text("one\n")
        self.ac("commit","test","baseline")
        self.ac("branch","trial")
        f.write_text("two\n")
        self.assertIn("+two",self.ac("diff"))
        self.ac("commit","test","change")
        f.write_text("unsaved\n")
        self.ac("rollback",success=False)
        self.assertEqual(f.read_text(),"unsaved\n")
        f.write_text("two\n")
        self.ac("rollback")
        self.assertEqual(f.read_text(),"one\n")
        self.ac("commit",".env","deny",success=False)

    def test_plan_does_not_run_project_code(self):
        self.ac("new","demo")
        for name in ("package.json","pnpm-lock.yaml","pyproject.toml","uv.lock","Cargo.toml","go.mod"):
            (self.project/name).write_text("touch RAN")
        (self.project/"compose.yaml").write_text("    platform: linux/amd64\n    ports:\n    volumes:\n")
        text=self.ac("plan")
        for word in ("pnpm","uv","go","cargo","amd64","ports","volumes"):
            self.assertIn(word,text)
        (self.project/"package-lock.json").touch()
        self.assertIn("conflict",self.ac("plan"))
        self.assertFalse((self.project/"RAN").exists())
        self.ac("install","fake",success=False)
        self.ac("remote","fake",success=False)

    def test_network_and_parallel_worktree(self):
        self.ac("new","demo")
        self.ac("worktree","other",success=False)
        self.assertFalse((self.base/"other").exists())
        self.ac("network","only","github.com")
        self.assertEqual(self.ac("network"),"github.com:443\n")
        self.ac("network","only","localhost",success=False)
        self.assertEqual(self.ac("network"),"github.com:443\n")
        self.ac("network","off")
        self.assertEqual(self.ac("network"),"offline\n")
        self.ac("network","default")
        self.assertIn("default",self.ac("network"))
        f=self.project/"example"
        f.write_text("saved")
        self.ac("commit","example","snapshot")
        f.write_text("edited")
        self.ac("worktree","other")
        self.assertEqual((self.base/"other"/"example").read_text(),"saved")
        self.assertEqual(f.read_text(),"edited")
        self.ac("worktree","other",success=False)
        self.ac("worktree","../bad",success=False)

    def test_dependencies_require_lock_and_explicit_selection(self):
        self.ac("new","demo")
        self.ac("restore","npm","--confirm",success=False)
        (self.project/"package-lock.json").touch()
        self.ac("restore","npm",success=False)
        self.ac("restore","bad","--confirm",success=False)
