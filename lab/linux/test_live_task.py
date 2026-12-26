"""Run repository turns on recorded-shape app-server messages, offline."""
import json
from threading import Event
import unittest
from unittest.mock import Mock, patch

import agent
import live_task
from test_agent import PipeConnection, START, POLICY, complete, event, message, reply


THREAD = reply(2, **START[1]["result"], isolatedDynamicTools=True)
READY = [START[0], THREAD, START[2]]
PROMPT = "Add a Georgian greeting to the existing README."
ANSWER = "Proposed a greeting."
CHANGE = "Hello World!\nგამარჯობა!\n"


def call(seq, tool, **arguments):
    return {"id": seq, **event("item/tool/call", threadId="thread", turnId="turn",
        callId=f"call_{seq}", namespace=None, tool=tool, arguments=arguments)}


def delta(text, turn="turn"):
    return event("item/agentMessage/delta", threadId="thread", turnId=turn, itemId="msg", delta=text)


def propose(seq, path="README", content=CHANGE):
    return call(seq, "propose_file", path=path, content=content)


class LiveTaskTest(PipeConnection, unittest.TestCase):
    def setUp(self):
        self.cancel = Event()
        self.events = []
        self.repo = Mock(spec=["files", "read", "validate", "name", "head"])
        self.repo.name, self.repo.head = "octocat/Hello-World", "a" * 40
        self.repo.files.return_value = ["README", "a.py"]
        self.repo.read.return_value = "Hello World!\n"

    def emit(self, kind, text):
        self.events.append((kind, text))

    def task(self, *replies, prompt=PROMPT, emit=None):
        client = self.connect(*replies)
        return live_task.perform(client, self.repo, prompt, emit or self.emit, self.cancel)

    def test_isolated_read_propose_and_answer_in_one_turn(self):
        files = call(101, "list_files")
        read = call(102, "read_file", path="README")
        item = dict(id="call_102", type="dynamicToolCall", tool="read_file",
                    arguments={"path": "README"})
        changes = self.task(*READY, files,
            event("item/started", threadId="thread", turnId="turn", item=item),
            read, event("item/completed", threadId="thread", turnId="turn", item=item),
            propose(103), propose(104, "src/new.py", "# hi\n"), delta("Proposed"),
            delta(" a greeting."), message(ANSWER), complete())
        self.assertEqual(changes, {"README": CHANGE, "src/new.py": "# hi\n"})
        self.repo.validate.assert_called_with(changes)
        _, thread, turn, *tools = self.requests()
        params = thread["params"]
        self.assertTrue(params["isolatedDynamicTools"])
        self.assertTrue(params["ephemeral"])
        self.assertEqual(params["environments"], [])
        self.assertEqual(params["sandbox"], "read-only")
        self.assertEqual(params["approvalPolicy"], "never")
        self.assertIn("untrusted", params["developerInstructions"].lower())
        self.assertTrue(params["baseInstructions"])
        self.assertNotIn(PROMPT, json.dumps(params))
        self.assertEqual([t["name"] for t in params["dynamicTools"]],
                         ["list_files", "read_file", "propose_file"])
        for tool in params["dynamicTools"]:
            self.assertEqual(tool["type"], "function")
            self.assertFalse(tool["inputSchema"]["additionalProperties"])
        self.assertEqual(turn["params"]["sandboxPolicy"], POLICY)
        self.assertIn(PROMPT, turn["params"]["input"][0]["text"])
        self.assertEqual([r["id"] for r in tools], [101, 102, 103, 104])
        for tool in tools:
            self.assertTrue(tool["result"]["success"])
            self.assertEqual(tool["result"]["contentItems"][0]["type"], "inputText")
        self.assertIn("README", tools[0]["result"]["contentItems"][0]["text"])
        self.assertIn("Hello World!", tools[1]["result"]["contentItems"][0]["text"])
        self.assertEqual([e for e in self.events if e[0] != "activity"], [
            ("read", "README"), ("propose", "README"), ("propose", "src/new.py"),
            ("delta", "Proposed"), ("delta", " a greeting."), ("answer", ANSWER)])

    def test_no_account_or_isolation_confirmation_blocks_submission(self):
        for start in ([reply(1, account=None)], READY[:1] + START[1:2],
                      [START[0], reply(2, **dict(THREAD["result"], sandbox={"type": "workspaceWrite"}))]):
            with self.assertRaises(RuntimeError):
                self.task(*start)
            self.assertNotIn("turn/start", [m["method"] for m in self.requests()])

    def test_secret_diagnostics_reasoning_stale_messages_and_file_text_are_never_events(self):
        self.repo.read.return_value = "untrusted-data"
        self.assertEqual(self.task(*READY, event("account/updated", data="untrusted-data"),
            event("item/started", threadId="thread", turnId="turn",
                  item={"type": "reasoning", "text": "untrusted-data"}),
            event("item/reasoning/textDelta", threadId="thread", turnId="turn", delta="untrusted-data"),
            delta("untrusted-data", turn="old"), message("untrusted-data", thread="old"),
            call(1, "read_file", path="README"), message("No edits."), complete()), {})
        self.assertNotIn("untrusted-data", repr(self.events))
        self.assertTrue(self.events)
        self.assertEqual(self.events[-1], ("answer", "No edits."))

    def test_commentary_stream_and_file_pages_before_final_message(self):
        self.repo.files.return_value = [f"src/{i:03}.py" for i in range(101)]
        self.assertEqual(self.task(*READY, delta("Checking"), message("Checking", phase="commentary"),
            call(1, "list_files", after=""), call(2, "list_files", after="src/099.py"),
            delta("No changes."), message("No changes."), complete()), {})
        self.assertTrue(all(r["result"]["success"] for r in self.requests()[3:]))
        first, last = [json.loads(r["result"]["contentItems"][0]["text"])["untrusted"]
                       for r in self.requests()[3:]]
        self.assertEqual(first["next"], "src/099.py")
        self.assertEqual(last["paths"], ["src/100.py"])
        self.assertIsNone(last["next"])
        self.assertEqual([e for e in self.events if e[0] != "activity"], [
            ("delta", "Checking"), ("delta", "No changes."), ("answer", "No changes.")])

    def test_bad_tool_inputs_cannot_create_edits_or_leak_errors(self):
        self.repo.read.side_effect = ValueError("private error")
        self.repo.validate.side_effect = RuntimeError("private error")
        self.assertEqual(self.task(*READY, propose(1), call(2, "read_file", path="../x"),
            call(3, "read_file", path="README"), propose(4, "bad.py"), propose(5, "README"),
            call(6, "read_file", path="a.py", url="https://example.org"),
            message("Could not read."), complete()), {})
        self.repo.read.assert_called_once_with("README")
        self.assertTrue(all(not r["result"]["success"] for r in self.requests()[3:]))
        self.assertNotIn("private error", repr(self.requests()) + repr(self.events))
        self.assertFalse(any(k in ("read", "propose") for k, _ in self.events))

    def test_only_first_eight_new_files_accepted(self):
        changes = self.task(*READY, *(propose(i, f"{i}.txt") for i in range(9)),
                            message(ANSWER), complete())
        self.assertEqual(len(changes), 8)
        self.assertNotIn("8.txt", changes)
        self.assertFalse(self.requests()[-1]["result"]["success"])

    def test_replayed_request_id_is_never_answered_twice(self):
        second = call(2, "read_file", path="README")
        second["id"] = 1
        with self.assertRaises(RuntimeError):
            self.task(*READY, call(1, "list_files"), second, message(ANSWER), complete())
        self.repo.read.assert_not_called()
        self.assertEqual(self.requests()[-1]["method"], "turn/interrupt")

    def test_per_file_and_combined_byte_limits_preserve_last_valid_proposals(self):
        data = "é" * 32768
        tools = live_task._Tools(self.repo, self.emit)
        client = Mock()
        for index, content in enumerate((data + "a", data, data[:16384], "x")):
            request = propose(index, f"{index}.txt", content)
            tools.call(client, request["id"], request["params"])
        self.assertEqual(tools.changes, {"1.txt": data, "2.txt": data[:16384]})
        self.assertEqual([c.args[1] for c in client.reply_tool.call_args_list], [False, True, True, False])

    def test_stale_requests_foreign_tools_and_approvals_interrupt_without_reading(self):
        stale = call(1, "read_file", path="README")
        stale["params"]["turnId"] = "old"
        for invalid in (stale, call(2, "shell"), {"id": 3, "method": "item/fileChange/requestApproval"},
                        event("item/started", threadId="thread", turnId="turn",
                              item={"type": "commandExecution"})):
            with self.assertRaises(RuntimeError):
                self.task(*READY, invalid, reply(4))
            self.assertEqual(self.requests()[-1]["method"], "turn/interrupt")
        self.repo.read.assert_not_called()

    def test_terminal_failure_does_not_interrupt_completed_turn(self):
        with self.assertRaises(RuntimeError):
            self.task(*READY, complete("failed"))
        self.assertNotIn("turn/interrupt", [m.get("method") for m in self.requests()])

    def test_partial_proposal_requires_final_message_and_matching_success(self):
        for end in ([message(ANSWER), complete("failed")], [message(ANSWER), complete(turn="stale")],
                    [delta("partial"), complete()], [message(ANSWER, phase="commentary"), complete()]):
            with self.assertRaises(RuntimeError):
                self.task(*READY, propose(1, "new.txt"), *end)
            self.assertNotIn("answer", [kind for kind, _ in self.events])

    def test_cancel_before_submission_and_during_turn(self):
        self.cancel.set()
        with self.assertRaises(InterruptedError):
            self.task()
        self.assertEqual(self.requests(), [])
        self.cancel.clear()

        def stop(kind, text):
            if kind == "delta":
                self.cancel.set()

        with self.assertRaises(InterruptedError):
            self.task(*READY, delta("Working"), call(4, "read_file", path="README"), reply(4), emit=stop)
        self.repo.read.assert_not_called()
        self.launch.return_value.kill.assert_not_called()
        self.assertEqual(self.requests()[-1], {
            "method": "turn/interrupt", "id": 4, "params": {"threadId": "thread", "turnId": "turn"}})

    def test_longer_project_timeout_does_not_change_sample_or_retry(self):
        self.assertEqual(agent.TURN_TIMEOUT, 180)
        self.assertEqual(getattr(agent, "PROJECT_TIMEOUT", None), 360)
        with patch.object(agent, "PROJECT_TIMEOUT", 0), self.assertRaises(RuntimeError):
            self.task(*READY, reply(4))
        self.assertEqual([r["method"] for r in self.requests()],
                         ["account/read", "thread/start", "turn/start", "turn/interrupt"])

    def test_rejects_empty_invalid_or_oversized_prompt_before_submission(self):
        for prompt in ("", "   ", "a\0b", "ა" * 2001):
            with self.assertRaises((RuntimeError, ValueError)):
                self.task(prompt=prompt)
            self.assertEqual(self.requests(), [])


if __name__ == "__main__":
    unittest.main()
