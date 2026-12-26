"""Exercise app-server JSONL over a local pipe, without Codex or credentials."""
import io
import json
import os
from pathlib import Path
import subprocess
import unittest
from unittest.mock import Mock, patch

import agent


PROXY = "http://127.0.0.1:12345"
SAMPLE = (Path(__file__).parents[1] / "checkout/shipping.py").read_text()
ACCOUNT = {"type": "chatgpt"}
DEVICE = {"type": "chatgptDeviceCode", "loginId": "login-1",
          "verificationUrl": "https://auth.openai.com/codex/device", "userCode": "ABCD-1234"}
POLICY = {"type": "readOnly", "networkAccess": False}


def reply(seq, **result):
    return {"id": seq, "result": result}


def event(method, **params):
    return {"method": method, "params": params}


def message(text, phase="final_answer", thread="thread", turn="turn"):
    return event("item/completed", threadId=thread, turnId=turn,
                 item={"id": "msg", "type": "agentMessage", "phase": phase, "text": text})


def complete(status="completed", thread="thread", turn="turn"):
    return event("turn/completed", threadId=thread, turn={"id": turn, "status": status})


LOGIN_OK = event("account/login/completed", loginId="login-1", success=True, error=None)
START = [reply(1, account=ACCOUNT),
         reply(2, thread={"id": "thread", "ephemeral": True}, approvalPolicy="never", sandbox=POLICY),
         reply(3, turn={"id": "turn", "status": "inProgress"})]


class PipeConnection:
    def connect(self, *replies):
        read_fd, write_fd = os.pipe()
        with os.fdopen(write_fd, "wb") as writer:
            for value in replies:
                writer.write(value if isinstance(value, bytes) else json.dumps(value).encode() + b"\n")
        self.sent = io.BytesIO()
        self.stdout = os.fdopen(read_fd, "rb")
        self.addCleanup(self.stdout.close)
        with patch("subprocess.Popen") as launch:
            self.launch = launch
            launch.return_value.stdout = self.stdout
            launch.return_value.stdin = self.sent
            client = agent.Agent(PROXY)
            self.addCleanup(client.close)
            return client

    def requests(self):
        return list(map(json.loads, self.sent.getvalue().splitlines()))


class AgentTest(PipeConnection, unittest.TestCase):
    def test_restricted_process_and_handshake(self):
        client = self.connect(reply(1, userAgent="test"), event("notice"),
                              reply(2, account=None), reply(3, account=ACCOUNT))
        command, = self.launch.call_args.args
        options = self.launch.call_args.kwargs
        self.assertIn("app-server", command)
        self.assertIn("features.shell_tool=false", command)
        self.assertIn("features.apps=false", command)
        self.assertIn("features.plugins=false", command)
        self.assertIn('cli_auth_credentials_store="ephemeral"', command)
        self.assertEqual((options["user"], options["group"], options["extra_groups"]),
                         (65534, 65534, []))
        self.assertEqual(options["stderr"], subprocess.DEVNULL)
        home = "/home/codex-lab"
        self.assertEqual(options["cwd"], home)
        self.assertEqual(options["env"], {
            "HOME": home, "CODEX_HOME": home + "/.codex", "PATH": "/usr/local/bin:/usr/bin:/bin",
            "HTTP_PROXY": PROXY, "HTTPS_PROXY": PROXY, "http_proxy": PROXY, "https_proxy": PROXY,
        })
        self.assertFalse(client.initialize())
        self.assertTrue(client.signed_in())
        requests = self.requests()
        self.assertEqual([r["method"] for r in requests],
                         ["initialize", "initialized", "account/read", "account/read"])
        self.assertEqual(requests[0]["params"].get("capabilities"), {"experimentalApi": True})
        self.assertNotIn("id", requests[1])
        self.assertEqual(requests[2]["params"], {"refreshToken": False})
        client.close()
        self.assertTrue(self.stdout.closed)

    def test_reject_nonlocal_proxy_before_launch(self):
        with patch("subprocess.Popen") as launch:
            for url in ("http://127.0.0.1:123@elsewhere", "http://127.0.0.1:0"):
                with self.assertRaises(ValueError):
                    agent.Agent(url)
            launch.assert_not_called()

    def test_device_code_shown_once_and_login_correlated_and_rechecked(self):
        for account in (ACCOUNT, None, {"type": "apiKey"}):
            client = self.connect(reply(1, **DEVICE),
                                  event("account/login/completed", loginId="old", success=False),
                                  LOGIN_OK, reply(2, account=account))
            announce = Mock()
            self.assertEqual(client.login(announce), account == ACCOUNT)
            announce.assert_called_once_with("ABCD-1234")
            start, check = self.requests()
            self.assertEqual(start["params"], {"type": "chatgptDeviceCode"})
            self.assertEqual(check["method"], "account/read")

    def test_never_show_unverified_or_unsafe_code(self):
        for changed in ({"verificationUrl": DEVICE["verificationUrl"] + "?bad"},
                        {"userCode": "CODE\nNEXT"}, {"type": "apiKey"}):
            client = self.connect(reply(1, **{**DEVICE, **changed}), reply(2, status="canceled"))
            announce = Mock()
            with self.assertRaises(RuntimeError):
                client.login(announce)
            announce.assert_not_called()

    def test_cancel_and_timeout_stop_the_pending_login(self):
        for timeout in (0, 600):
            client = self.connect(reply(1, **DEVICE), reply(2, status="canceled"))
            with patch.object(agent, "LOGIN_TIMEOUT", timeout):
                self.assertFalse(client.login(lambda code: client.cancel.set() if timeout else None))
            self.assertEqual(self.requests()[-1], {"id": 2, "method": "account/login/cancel",
                                                  "params": {"loginId": "login-1"}})

    def test_login_failure_and_logout_confirmation(self):
        client = self.connect(reply(1, **DEVICE),
                              event("account/login/completed", loginId="login-1", success=False))
        self.assertFalse(client.login(Mock()))
        for account in (None, ACCOUNT, {"type": "apiKey"}):
            client = self.connect(reply(1), reply(2, account=account))
            self.assertEqual(client.logout(), account is None)
            self.assertEqual([r["method"] for r in self.requests()], ["account/logout", "account/read"])

    def test_only_original_fixture_and_chatgpt_may_start_a_turn(self):
        for account, original in ((None, SAMPLE), ({"type": "apiKey"}, SAMPLE),
                                  (ACCOUNT, SAMPLE + "# extra input\n")):
            client = self.connect(reply(1, account=account))
            with self.assertRaises(RuntimeError):
                client.solve(original)
            self.assertNotIn("thread/start", [r["method"] for r in self.requests()])

    def test_only_actual_matching_message_after_completed_turn(self):
        answer = SAMPLE.replace(">", ">=")
        client = self.connect(*START, message("commentary", phase="commentary"),
                              message("```python\n" + answer + "```"),
                              message("other", thread="other"), message("stale", turn="old"),
                              complete("failed", turn="other"), complete())
        self.assertEqual(client.solve(SAMPLE), answer)
        _, thread, turn = self.requests()
        self.assertEqual(thread["method"], "thread/start")
        self.assertNotIn("dynamicTools", thread["params"])
        self.assertTrue(thread["params"]["ephemeral"])
        self.assertEqual(thread["params"]["sandbox"], "read-only")
        self.assertEqual(thread["params"]["approvalPolicy"], "never")
        self.assertEqual(turn["method"], "turn/start")
        self.assertEqual(turn["params"]["threadId"], "thread")
        self.assertEqual(turn["params"]["sandboxPolicy"], POLICY)
        self.assertEqual(turn["params"]["approvalPolicy"], "never")
        prompt, = turn["params"]["input"]
        self.assertIn(SAMPLE, prompt["text"])
        self.assertIn("100 GEL", prompt["text"])

    def test_message_text_is_never_replaced_by_a_local_fix(self):
        client = self.connect(*START, message(SAMPLE.rstrip("\n"), phase=None), complete())
        self.assertEqual(client.solve(SAMPLE), SAMPLE)

    def test_incomplete_wrong_or_failed_turn_cannot_return_code(self):
        for sequence in ([message(SAMPLE)], [message(SAMPLE), complete("failed")],
                         [message(SAMPLE), complete("interrupted")],
                         [message(SAMPLE, turn="other"), complete()],
                         [message(SAMPLE, phase="partial_answer"), complete()],
                         [message(SAMPLE, phase="commentary"), complete()],
                         [message(SAMPLE), complete(thread="other")],
                         [event("item/agentMessage/delta", delta=SAMPLE), complete()]):
            client = self.connect(*START, *sequence)
            with self.assertRaises(RuntimeError):
                client.solve(SAMPLE)

    def test_weaker_sandbox_or_tool_request_fails_closed(self):
        for policy in ({"type": "workspaceWrite"}, {"type": "readOnly", "networkAccess": True},
                       {"type": "readOnly", "networkAccess": 0}):
            client = self.connect(START[0], reply(2, thread={"id": "thread", "ephemeral": True},
                                                  approvalPolicy="never", sandbox=policy))
            with self.assertRaises(RuntimeError):
                client.solve(SAMPLE)
            self.assertNotIn("turn/start", [r["method"] for r in self.requests()])
        client = self.connect(*START, {"method": "item/commandExecution/requestApproval", "id": 4},
                              message(SAMPLE), complete())
        with self.assertRaises(RuntimeError):
            client.solve(SAMPLE)
        self.assertEqual(self.requests()[-1]["method"], "turn/interrupt")

    def test_read_only_default_network_access_is_false(self):
        thread = reply(2, thread={"id": "thread", "ephemeral": True}, approvalPolicy="never",
                       sandbox={"type": "readOnly"})
        client = self.connect(START[0], thread, START[2], message(SAMPLE), complete())
        self.assertEqual(client.solve(SAMPLE), SAMPLE)
        self.assertEqual(self.requests()[-1]["params"]["sandboxPolicy"], POLICY)

    def test_lost_transport_does_not_expose_diagnostics(self):
        client = self.connect()
        with patch.object(self.sent, "write", side_effect=BrokenPipeError("bad-data")):
            with self.assertRaises(RuntimeError) as failure:
                client.signed_in()
        self.assertNotIn("bad-data", str(failure.exception))

    def test_unexpected_tool_interrupts_the_live_turn(self):
        client = self.connect(*START, event("item/started", threadId="thread", turnId="turn",
                                           item={"type": "commandExecution"}), reply(4))
        with self.assertRaises(RuntimeError):
            client.solve(SAMPLE)
        self.assertEqual(self.requests()[-1]["method"], "turn/interrupt")

    def test_sample_does_not_serve_dynamic_tools(self):
        client = self.connect(*START, {"id": 15, **event("item/tool/call", threadId="thread",
            turnId="turn", callId="call_1", tool="list_files", arguments={})}, reply(4))
        with self.assertRaises(RuntimeError):
            client.solve(SAMPLE)
        self.assertEqual(self.requests()[-1]["method"], "turn/interrupt")
        self.assertEqual(len(self.requests()), 4)

    def test_turn_timeout_interrupts_the_matching_request(self):
        client = self.connect(*START, reply(4))
        with patch.object(agent, "TURN_TIMEOUT", 0), self.assertRaises(RuntimeError):
            client.solve(SAMPLE)
        self.assertEqual(self.requests()[-1], {
            "method": "turn/interrupt", "id": 4, "params": {"threadId": "thread", "turnId": "turn"}
        })

    def test_bad_turn_start_cannot_be_redeemed_by_a_late_message(self):
        client = self.connect(*START[:2], reply(3, turn={"id": "turn", "status": "failed"}),
                              message(SAMPLE), complete())
        with self.assertRaises(RuntimeError):
            client.solve(SAMPLE)

    def test_malformed_initialize_and_account_state_are_not_signed_out(self):
        for values in ([reply(1, userAgent=True), reply(2, account=None)],
                       [reply(1, userAgent="test"), reply(2, account={})]):
            with self.assertRaises(RuntimeError):
                self.connect(*values).initialize()

    def test_protocol_errors_never_surface_payloads(self):
        for bad in (b"bad-data\n", {"id": 1, "error": {"message": "bad-data"}},
                    reply(1, unexpected="bad-data"), reply(2, account=ACCOUNT)):
            client = self.connect(bad)
            with self.assertRaises(RuntimeError) as failure:
                client.signed_in()
            self.assertNotIn("bad-data", str(failure.exception))


if __name__ == "__main__":
    unittest.main()
