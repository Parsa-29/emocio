"""Exercise the guest's live checks with offline Codex and Docker responses."""
import io
import json
import subprocess
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import codex_check

# The guest installs the existing lab handshake under this name.
with patch.dict("sys.modules", codex_protocol=codex_check):
    import session


INIT = {"id": 1, "result": {"userAgent": "test"}}
SIGNED_OUT = {"id": 2, "result": {"account": None}}
PING_OK = b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK"


class SessionTest(unittest.TestCase):
    def run_checks(self, replies, pings):
        server = SimpleNamespace(stdin=io.StringIO(), stdout=map(json.dumps, replies),
                                 poll=lambda: None)
        output = io.StringIO()
        with patch("socket.socket") as socket, patch("time.sleep") as sleep, \
                patch("signal.alarm"), redirect_stdout(output), self.assertRaises(RuntimeError):
            sock = socket.return_value.__enter__.return_value
            sock.makefile.side_effect = map(io.BytesIO, pings)
            session.monitor(server)
        lines = output.getvalue().splitlines()
        self.assertEqual(sleep.call_count, len(lines))
        for call in sleep.call_args_list:
            self.assertEqual(call.args, (20,))
        for call in sock.connect.call_args_list:
            self.assertEqual(call.args, ("/run/docker.sock",))
        return lines, list(map(json.loads, server.stdin.getvalue().splitlines()))

    def test_healthy_until_codex_stops_replying(self):
        replies = [INIT, SIGNED_OUT, {"method": "notice"}, {"id": 3, "result": {"account": None}}]
        lines, requests = self.run_checks(replies, [PING_OK, PING_OK])
        self.assertEqual(lines, ["AC READY", "AC ALIVE"])
        self.assertEqual([m["method"] for m in requests], [
            "initialize", "initialized", "account/read", "account/read", "account/read"])
        for seq, request in enumerate(requests[2:], start=2):
            self.assertEqual(request, {"id": seq, "method": "account/read",
                                       "params": {"refreshToken": False}})

    def test_failed_handshake_or_dead_daemon_prevents_ready(self):
        for replies, pings in (([INIT], []), ([INIT, SIGNED_OUT], [PING_OK.replace(b"200", b"500")])):
            lines, _ = self.run_checks(replies, pings)
            self.assertEqual(lines, [])

    def test_account_change_or_bad_ping_stops_heartbeats(self):
        for result, ping in (({"account": {}}, PING_OK), ({}, PING_OK),
                             ({"account": None}, PING_OK[:-2] + b"NO")):
            lines, _ = self.run_checks([INIT, SIGNED_OUT, {"id": 3, "result": result}],
                                       [PING_OK, ping])
            self.assertEqual(lines, ["AC READY"])


class GuestBootTest(unittest.TestCase):
    def test_refuses_host_execution(self):
        boot = Path(__file__).with_name("session.sh")
        self.assertTrue(boot.is_file())
        self.assertEqual(boot.read_text().splitlines()[1], '[ "$$" = 1 ] || exit 1')
        result = subprocess.run(["sh", boot], capture_output=True)
        self.assertEqual((result.returncode, result.stdout), (1, b""))


if __name__ == "__main__":
    unittest.main()
