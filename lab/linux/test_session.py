"""Exercise signed-out, signed-in, failure and actual task command ordering."""
import unittest
from unittest.mock import Mock, patch
import session


class SessionTest(unittest.TestCase):
    def setUp(self):
        self.client = Mock()
        self.client.signed_in.return_value = False
        self.repo = Mock()
        self.events = []
        self.trial = session.Trial(self.client, "proxy", self.repo, self.events.append)

    def test_project_requests_use_same_auth_and_shared_cancel(self):
        self.trial.projects = Mock()
        self.trial.authenticated = True
        self.trial.execute("PROJECT payload")
        self.trial.projects.execute.assert_called_once_with(
            "PROJECT payload", True, self.trial.cancel_project)
        self.trial.stop()
        self.assertTrue(self.trial.cancel_project.is_set())
        self.trial.projects.stop.assert_called_once()

    def test_wire_handles_split_long_requests_and_multiple_commands(self):
        line = b"PROJECT " + b"x" * 10000
        rest = b""
        received = []
        for part in (line[:4096], line[4096:], b"\nCANCEL_PROJECT\nST", b"OP\n"):
            commands, rest = session.frames(rest, part)
            received.extend(commands)
        self.assertEqual(received, [line.decode(), "CANCEL_PROJECT", "STOP"])
        self.assertFalse(rest)
        with self.assertRaises(ValueError):
            session.frames(b"x" * 16384, b"y")

    def test_signed_out_and_unknown_commands_do_not_run_a_turn(self):
        for command in ["RUN", "RUN shell", "random"]:
            with self.assertRaises(ValueError):
                self.trial.execute(command)
        self.client.solve.assert_not_called()

    def test_login_must_recheck_and_job_uses_the_real_reply(self):
        def login(announce):
            announce("ABCD-1234")
            return True
        self.client.login.side_effect = login
        self.client.signed_in.return_value = True
        self.trial.execute("LOGIN")
        self.assertEqual(self.events, ["AC CODE ABCD-1234", "AC SIGNED_IN"])
        self.repo.pending.return_value = "source"
        self.client.solve.return_value = "model reply"
        self.repo.evidence.return_value = "AC WORK hash data"
        self.trial.execute("RUN")
        self.client.solve.assert_called_once_with("source")
        self.repo.apply.assert_called_once_with("model reply")
        self.assertEqual(self.events[-1], "AC WORK hash data")
        self.client.logout.return_value = True
        self.trial.execute("LOGOUT")
        self.assertEqual(self.events[-1], "AC SIGNED_OUT")

    def test_failed_login_does_not_send_an_error_payload(self):
        self.client.login.side_effect = RuntimeError("private")
        self.trial.execute("LOGIN")
        self.assertEqual(self.events, ["AC LOGIN_ERROR"])

    def test_bad_candidate_and_failed_turn_are_distinct(self):
        self.client.signed_in.return_value = True
        self.trial.execute("LOGIN")
        self.client.solve.side_effect = RuntimeError("sensitive")
        self.trial.execute("RUN")
        self.assertEqual(self.events[-1], "AC TASK_ERROR")
        self.repo.apply.assert_not_called()
        self.client.solve.side_effect = None
        self.repo.apply.side_effect = ValueError()
        self.trial.execute("RUN")
        self.assertEqual(self.events[-1], "AC RESULT_ERROR")

    def test_healthy_docker_required(self):
        with patch("socket.socket") as socket:
            sock = socket.return_value.__enter__.return_value
            import io
            sock.makefile.return_value = io.BytesIO(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nNO")
            with self.assertRaises(RuntimeError):
                session.ping_docker()


class GuestBootTest(unittest.TestCase):
    def test_refuses_host_execution(self):
        import subprocess
        from pathlib import Path
        boot = Path(__file__).with_name("session.sh")
        self.assertEqual(boot.read_text().splitlines()[1], '[ "$$" = 1 ] || exit 1')
        self.assertEqual(subprocess.run(["sh", boot], capture_output=True).returncode, 1)
