"""Test the offline protocol without launching Codex or using credentials."""
import io
import json
import unittest
from types import SimpleNamespace

from codex_check import check


def server(*responses):
    return SimpleNamespace(stdin=io.StringIO(), stdout=map(json.dumps, responses))


INIT = {"id": 1, "result": {"userAgent": "test"}}


class CodexCheckTest(unittest.TestCase):
    def test_no_token_refresh_or_model_call(self):
        process = server(INIT, {"method": "notice"}, {"id": 2, "result": {"account": None}})
        check(process)
        messages = list(map(json.loads, process.stdin.getvalue().splitlines()))
        self.assertEqual([m["method"] for m in messages], ["initialize", "initialized", "account/read"])
        self.assertNotIn("id", messages[1])
        self.assertEqual(messages[-1]["params"], {"refreshToken": False})

    def test_no_false_success_on_missing_or_unexpected_account(self):
        for response in ({"id": 2, "error": {}}, {"id": 2, "result": {}},
                         {"id": 2, "result": {"account": {}}}, {"id": 3, "result": {}}):
            with self.assertRaises(RuntimeError):
                check(server(INIT, response))


if __name__ == "__main__":
    unittest.main()
