"""Guest protocol tests with GitHub and account-backed calls replaced locally."""
import base64
import json
import threading
import unittest
from unittest.mock import Mock, patch

import github_repo
import live_task
import projects

ROW = {"name": "owner/repo", "private": True, "size": 2}
TOKEN = "github_pat_" + "a" * 80


def packet(sequence, op, **fields):
    data = json.dumps({"id": sequence, "op": op, **fields}, ensure_ascii=False)
    return "PROJECT " + base64.b64encode(data.encode()).decode()


class ProjectsTest(unittest.TestCase):
    def setUp(self):
        self.events = []
        self.sequence = 0
        self.cancel = threading.Event()
        self.client = object()
        self.projects = projects.Projects("proxy", self.client, self.receive)
        self.catalog = self.enterContext(patch.object(github_repo, "catalog", return_value=[ROW]))
        self.repo = Mock(head="a"*40)
        self.repo.name = ROW["name"]
        self.repo.files.return_value = ["README"]
        self.repo.read.return_value = "original\n"
        self.repo.apply.return_value = "b"*40
        self.checkout = self.enterContext(patch.object(github_repo, "checkout", return_value=self.repo))
        self.task = self.enterContext(patch.object(live_task, "perform", return_value={}))

    def receive(self, line):
        self.assertLess(len(line), 4096)
        self.assertTrue(line.startswith("AC PROJECT "))
        body = base64.b64decode(line.removeprefix("AC PROJECT "), validate=True)
        self.assertNotIn(TOKEN.encode(), body)
        self.events.append(json.loads(body))

    def call(self, op, authenticated=True, **fields):
        self.events.clear()
        self.sequence += 1
        command = packet(self.sequence, op, **fields)
        self.projects.execute(command, authenticated, self.cancel)
        self.assertEqual({event.pop("id") for event in self.events}, {self.sequence})
        return self.events[-1]

    def select(self):
        self.assertEqual(self.call("list", token=TOKEN),
                         {"kind": "list", "repos": [ROW], "page": 1, "query": "", "connected": True})
        self.assertEqual(self.call("open", name=ROW["name"]),
                         {"kind": "opened", "name": ROW["name"], "head": "a"*40, "files": 1})

    def test_catalog_and_selection_use_only_this_session_and_listed_names(self):
        self.assertEqual(self.call("list", False, query="სიტყვა", page=2),
                         {"kind": "list", "repos": [ROW], "page": 2, "query": "სიტყვა", "connected": False})
        self.catalog.assert_called_once_with("proxy", "სიტყვა", "", 2)
        self.assertEqual(self.call("open", name="owner/other")["kind"], "error")
        self.checkout.assert_not_called()
        self.select()
        self.assertEqual(self.checkout.call_args.args[0:3], ("proxy", ROW["name"], TOKEN))
        self.assertEqual(self.call("close"), {"kind": "closed"})
        self.assertEqual(self.call("open", name=ROW["name"])["kind"], "opened")
        self.assertTrue(self.call("list")["connected"])
        self.assertEqual(self.call("forget"), {"kind": "forgotten"})
        self.assertEqual(self.call("open", name=ROW["name"])["kind"], "error")
        self.assertFalse(self.call("list")["connected"])
        self.assertEqual(self.catalog.call_args.args[2], "")

    def test_error_codes_are_safe_and_bad_frames_cannot_send_tokens(self):
        for frame in ["PROJECT !", packet(True, "list"), packet(0, "list"), packet(1, "list", query=TOKEN)]:
            self.projects.execute(frame, False, self.cancel)
            self.assertEqual(self.events[-1]["text"], "INVALID")
        self.catalog.assert_not_called()
        self.sequence = 1
        for code, expected in [("RATE_LIMIT", "RATE_LIMIT"), (TOKEN, "INVALID")]:
            self.catalog.side_effect = github_repo.GitHubError(code)
            self.assertEqual(self.call("list", token=TOKEN), {"kind": "error", "text": expected})
        self.catalog.side_effect = None
        self.assertFalse(self.call("list")["connected"])

    def test_cancelled_open_keeps_selection_empty(self):
        def clone(proxy, name, token, progress, cancel):
            progress("Opening local repository")
            cancel.set()
            return self.repo

        self.checkout.side_effect = clone
        self.call("list")
        self.assertEqual(self.call("open", name=ROW["name"]), {"kind": "cancelled"})
        self.assertEqual(self.events[0]["kind"], "activity")
        self.cancel.clear()
        self.assertEqual(self.call("run", prompt="edit")["kind"], "error")
        self.task.assert_not_called()

    def test_run_needs_auth_current_selection_and_valid_prompt(self):
        self.select()
        self.assertEqual(self.call("run", False, prompt="edit")["text"], "AUTH")
        for invalid in ("", " ", "a\0b", "ა" * 2001, TOKEN):
            self.assertEqual(self.call("run", prompt=invalid)["text"], "INVALID")
        self.call("close")
        self.assertEqual(self.call("run", prompt="edit")["text"], "INVALID")
        self.task.assert_not_called()

    def test_turn_streams_before_completion_and_only_applies_after_review(self):
        self.select()
        changes = {"README": "original\nnew line\n", "greeting.txt": "ქართული"}

        def turn(client, repo, prompt, emit, cancel):
            self.assertIs(client, self.client)
            self.assertIs(repo, self.repo)
            self.assertEqual(prompt, "შეცვალე README")
            emit("read", "README")
            self.assertEqual(self.events[0]["kind"], "read")
            emit("delta", "ვკითხულობ\nAC FAILED command")
            emit("propose", "greeting.txt")
            emit("answer", "🙂" * 2000)
            return changes

        self.task.side_effect = turn
        self.assertEqual(self.call("run", prompt="შეცვალე README"), {"kind": "done", "changes": 2})
        self.assertEqual(self.events[1], {"kind": "delta", "text": "ვკითხულობ\nAC FAILED command"})
        self.assertEqual("".join(e["text"] for e in self.events if e["kind"] == "answer"), "🙂"*2000)
        diff = "".join(e["text"] for e in self.events if e["kind"] == "diff")
        self.assertIn("--- a/README\n+++ b/README\n", diff)
        self.assertIn(" original\n+new line\n", diff)
        self.assertIn("--- /dev/null\n+++ b/greeting.txt\n", diff)
        self.assertIn("+ქართული\n\\ No newline at end of file\n", diff)
        for op in ("list", "open", "run", "forget", "close"):
            self.assertEqual(self.call(op)["text"], "PENDING")
        self.repo.apply.assert_not_called()
        self.repo.files.return_value = ["README", "greeting.txt"]
        self.assertEqual(self.call("apply"), {"kind": "applied", "head": "b"*40, "files": 2})
        self.assertEqual(self.call("apply")["kind"], "error")
        self.repo.apply.assert_called_once_with(changes)
        self.task.assert_called_once()

    def test_discard_and_empty_answer_never_apply(self):
        self.select()
        self.task.return_value = {"README": "original\n"}
        self.assertEqual(self.call("run", prompt="question"), {"kind": "done", "changes": 0})
        self.task.return_value = {"README": "edited"}
        self.assertEqual(self.call("run", prompt="edit")["changes"], 1)
        self.assertEqual(self.call("discard"), {"kind": "discarded"})
        self.assertEqual(self.call("apply")["kind"], "error")
        self.repo.apply.assert_not_called()

    def test_does_not_apply_incomplete_preview_or_invalid_changes(self):
        self.select()
        self.task.return_value = {"README": "ა" * 16000}
        self.assertEqual(self.call("run", prompt="write")["text"], "LIMIT")
        self.assertEqual(len(self.events), 1)
        self.task.return_value = {"README": "blocked"}
        self.repo.validate.side_effect = github_repo.GitHubError("INVALID")
        self.assertEqual(self.call("run", prompt="edit")["kind"], "error")
        self.assertEqual(self.call("apply")["kind"], "error")
        self.repo.apply.assert_not_called()

    def test_late_cancel_and_replayed_request_do_not_leave_or_resubmit_a_proposal(self):
        self.select()

        def cancel_turn(client, repo, prompt, emit, cancel):
            cancel.set()
            return {"README": "late"}

        self.task.side_effect = cancel_turn
        self.assertEqual(self.call("run", prompt="edit"), {"kind": "cancelled"})
        self.cancel.clear()
        self.sequence -= 1
        self.assertEqual(self.call("run", prompt="edit")["kind"], "error")
        self.task.assert_called_once()
        self.assertEqual(self.call("apply")["kind"], "error")
        self.repo.apply.assert_not_called()

    def test_codex_failure_is_fixed_code_and_never_retried(self):
        self.select()
        self.task.side_effect = RuntimeError(TOKEN)
        self.assertEqual(self.call("run", prompt="edit"), {"kind": "error", "text": "CODEX"})
        self.task.assert_called_once()
        self.repo.apply.assert_not_called()

    def test_stop_prevents_publication(self):
        self.select()
        self.task.return_value = {"README": "edited"}
        self.assertEqual(self.call("run", prompt="edit")["changes"], 1)
        self.projects.stop()
        self.assertEqual(self.call("apply"), {"kind": "cancelled"})
        self.repo.apply.assert_not_called()

    def test_stop_waits_for_checkout_cleanup_before_unmount(self):
        started = threading.Event()
        cleanup = threading.Event()
        stopped = threading.Event()

        def clone(proxy, name, token, progress, cancel):
            started.set()
            cleanup.wait(timeout=2)
            raise github_repo.GitHubError("CANCELLED")

        self.checkout.side_effect = clone
        self.call("list")
        self.sequence += 1
        command = packet(self.sequence, "open", name=ROW["name"])
        worker = threading.Thread(target=self.projects.execute, args=(command, False, self.cancel))
        worker.start()
        self.assertTrue(started.wait(timeout=1))
        self.cancel.set()

        def stop():
            self.projects.stop()
            stopped.set()

        stopper = threading.Thread(target=stop)
        stopper.start()
        try:
            self.assertFalse(stopped.wait(timeout=0.05))
        finally:
            cleanup.set()
            worker.join(timeout=1)
            stopper.join(timeout=1)
        self.assertTrue(stopped.is_set())
        self.assertEqual(self.events[-1]["kind"], "cancelled")
