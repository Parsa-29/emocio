import base64
import pathlib
import tempfile
import unittest
from unittest.mock import patch

import workspace

FIXTURE = pathlib.Path(__file__).parents[1] / "checkout/shipping.py"
ORIGINAL = FIXTURE.read_text()
FIXED = ORIGINAL.replace(" > ", " >= ")


class WorkspaceTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = pathlib.Path(tmp.name) / "repo"
        self.repo = workspace.Workspace(self.path, FIXTURE)

    def test_initial_commit_preserved_across_restarts(self):
        before = self.repo.evidence()
        self.assertRegex(before, "^AC WORK [0-9a-f]{40} ")
        self.assertEqual(base64.b64decode(before.split()[-1]), ORIGINAL.encode())
        self.assertEqual(workspace.Workspace(self.path, FIXTURE).evidence(), before)

    def test_reject_unknown_content_and_unverified_candidates(self):
        with patch("workspace.container_check") as check:
            with self.assertRaises(ValueError):
                self.repo.apply("import os")
            check.assert_not_called()
            check.side_effect = RuntimeError()
            with self.assertRaises(RuntimeError):
                self.repo.apply(FIXED)
        self.assertEqual(self.repo.pending(), ORIGINAL)
        (self.path / "shipping.py").write_text("other")
        with self.assertRaises(ValueError):
            workspace.Workspace(self.path, FIXTURE)
        self.assertEqual((self.path / "shipping.py").read_text(), "other")

    def test_docker_check_before_save_and_no_duplicate_submission(self):
        before = self.repo.evidence()
        with patch("workspace.container_check") as check:
            self.repo.apply(FIXED)
        check.assert_called_once_with(FIXED)
        saved = workspace.Workspace(self.path, FIXTURE)
        self.assertNotEqual(before.split()[2], saved.evidence().split()[2])
        self.assertEqual(base64.b64decode(saved.evidence().split()[-1]), FIXED.encode())
        with self.assertRaises(ValueError):
            saved.pending()

    def test_missing_and_symlink_files_are_not_replaced(self):
        f = self.path / "shipping.py"
        f.unlink()
        with self.assertRaises(ValueError):
            workspace.Workspace(self.path, FIXTURE)
        f.symlink_to(FIXTURE.resolve())
        with self.assertRaises(ValueError):
            workspace.Workspace(self.path, FIXTURE)

    def test_interrupted_commit_recovered_on_exclusive_guest_volume(self):
        (self.path / "shipping.py").write_text(FIXED)
        for name in ("index.lock", "refs/heads/main.lock", "HEAD.lock"):
            (self.path / ".git" / name).write_text("interrupted")
        recovered = workspace.Workspace(self.path, FIXTURE)
        self.assertEqual(base64.b64decode(recovered.evidence().split()[-1]), FIXED.encode())

    def test_live_container_path_checks_both_boundaries_and_works_as_negative_control(self):
        with patch("workspace.subprocess.run") as docker:
            docker.return_value.stdout = "500 500\n"
            workspace.container_check(ORIGINAL, expected="500 500")
            with self.assertRaises(ValueError):
                workspace.container_check(ORIGINAL)
            docker.return_value.stdout = "0 500\n"
            workspace.container_check(FIXED)
            self.assertIn("--network", docker.call_args.args[0])
            self.assertIn(FIXED, docker.call_args.kwargs["input"])
