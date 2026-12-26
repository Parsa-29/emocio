"""Single-owner Codex app-server connection for the guest."""
from contextlib import contextmanager
import json
import os
import re
import select
import subprocess
import threading
import time


HOME = "/home/codex-lab"
DEVICE_URL = "https://auth.openai.com/codex/device"
LOGIN_TIMEOUT = 600
TURN_TIMEOUT = 180
PROJECT_TIMEOUT = 360
READ_ONLY = {"type": "readOnly", "networkAccess": False}
ORIGINAL = "def shipping_fee(total):\n    return 0 if total > 10000 else 500\n"


class TurnFailed(RuntimeError):
    """The server already ended this turn. Do not interrupt it again."""


def _object(value):
    if not isinstance(value, dict):
        raise RuntimeError("Invalid Codex response")
    return value


def _identifier(value):
    if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", value):
        raise RuntimeError("Invalid Codex identifier")
    return value


def _file(text):
    # Only unwrap a single code block and normalize the final newline. The
    # workspace must still compare the result byte for byte before using it.
    if not isinstance(text, str) or not text or len(text) > 1024:
        raise RuntimeError("Missing or invalid Codex answer")
    text = text.replace("\r\n", "\n").removesuffix("\n")
    fenced = re.fullmatch(r"```(?:python|py)?\n([^`]+)\n```", text)
    return (fenced[1] if fenced else text) + "\n"


class Agent:
    def __init__(self, proxy: str):
        match = re.fullmatch(r"http://127\.0\.0\.1:([0-9]{1,5})", proxy)
        if not match or not 0 < int(match[1]) <= 65535:
            raise ValueError("Expected guest loopback proxy")
        self.cancel = threading.Event()
        self.sequence = 0
        self.buffer = bytearray()
        # Read-only sandboxes can still run shell commands. Remove the shell
        # tools themselves, as well as web search and subagents.
        self.server = subprocess.Popen(
            ["codex", "app-server", "-c", "features.shell_tool=false",
             "-c", "features.shell_snapshot=false", "-c", "features.multi_agent=false",
             "-c", "features.apps=false", "-c", "features.plugins=false",
             "-c", "features.image_generation=false", "-c", "features.memories=false",
             "-c", 'web_search="disabled"', "-c", "analytics.enabled=false",
             "-c", 'forced_login_method="chatgpt"', "-c", 'cli_auth_credentials_store="ephemeral"'],
            user=65534, group=65534, extra_groups=[], cwd=HOME, umask=0o077,
            env={"HOME": HOME, "CODEX_HOME": HOME + "/.codex", "PATH": "/usr/local/bin:/usr/bin:/bin",
                 "HTTP_PROXY": proxy, "HTTPS_PROXY": proxy, "http_proxy": proxy, "https_proxy": proxy},
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)

    def close(self):
        self.cancel.set()
        self.server.kill()
        self.server.wait(timeout=5)
        self.server.stdin.close()
        self.server.stdout.close()

    def _receive(self, deadline, cancel=None, allow_tools=False):
        # Read directly from the pipe so even partial JSON lines are bounded
        # by the deadline and cancellation can wake a pending login.
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0 or (cancel is not None and cancel.is_set()):
                return None
            end = self.buffer.find(b"\n")
            if end >= 0:
                line = self.buffer[:end]
                del self.buffer[:end + 1]
                try:
                    msg = _object(json.loads(line))
                except (ValueError, RecursionError):
                    raise RuntimeError("Invalid Codex JSON") from None
                if ("id" in msg and "method" in msg
                        and not (allow_tools and msg["method"] == "item/tool/call")):
                    raise RuntimeError("Unexpected Codex server request")
                return msg
            if len(self.buffer) >= 1024 * 1024:
                raise RuntimeError("Oversized Codex response")
            try:
                fd = self.server.stdout.fileno()
                wait = min(remaining, 0.25) if cancel is not None else remaining
                if not select.select([fd], [], [], wait)[0]:
                    continue
                data = os.read(fd, 16384)
            except (OSError, ValueError):
                raise RuntimeError("Codex read failed") from None
            if not data:
                raise RuntimeError("Codex disconnected")
            self.buffer.extend(data)

    def _send(self, message):
        try:
            self.server.stdin.write(json.dumps(message).encode() + b"\n")
            self.server.stdin.flush()
        except (OSError, ValueError):
            raise RuntimeError("Codex write failed") from None

    def _request(self, method, params=None):
        self.sequence += 1
        request = {"id": self.sequence, "method": method}
        if params is not None:
            request["params"] = params
        self._send(request)
        interrupt = method == "turn/interrupt"
        deadline = time.monotonic() + (10 if interrupt else 90)
        while (msg := self._receive(deadline, allow_tools=interrupt)) is not None:
            # An interrupt can race a dynamic call. Never execute it or confuse
            # its server-assigned id with the acknowledgement of our request.
            if "method" in msg or "id" not in msg:
                continue
            if type(msg["id"]) is not int or msg["id"] != self.sequence or "error" in msg:
                raise RuntimeError("Codex request failed")
            return _object(msg.get("result"))
        raise RuntimeError("Codex request timed out")

    def initialize(self) -> bool:
        client = {"name": "emocio_lab", "title": "Emocio", "version": "0.1"}
        identity = self._request("initialize", {
            "clientInfo": client, "capabilities": {"experimentalApi": True},
        }).get("userAgent")
        if not isinstance(identity, str) or not identity:
            raise RuntimeError("Missing Codex identity")
        self._send({"method": "initialized", "params": {}})
        return self.signed_in()

    def _account(self):
        result = self._request("account/read", {"refreshToken": False})
        if "account" not in result:
            raise RuntimeError("Missing Codex account state")
        account = result["account"]
        if account is None:
            return None
        kind = _object(account).get("type")
        if not isinstance(kind, str) or not kind:
            raise RuntimeError("Invalid Codex account type")
        return kind

    def signed_in(self) -> bool:
        return self._account() == "chatgpt"

    def login(self, announce) -> bool:
        device = self._request("account/login/start", {"type": "chatgptDeviceCode"})
        login_id = _identifier(device.get("loginId"))
        code = device.get("userCode")
        if (device.get("type") != "chatgptDeviceCode" or device.get("verificationUrl") != DEVICE_URL
                or not isinstance(code, str) or not re.fullmatch(r"[A-Z0-9][A-Z0-9-]{4,14}[A-Z0-9]", code)):
            self._request("account/login/cancel", {"loginId": login_id})
            raise RuntimeError("Invalid device login")
        deadline = time.monotonic() + LOGIN_TIMEOUT
        if not self.cancel.is_set():
            announce(code)
        while (msg := self._receive(deadline, cancel=self.cancel)) is not None:
            if msg.get("method") != "account/login/completed":
                continue
            result = _object(msg.get("params"))
            if result.get("loginId") == login_id:
                return (result.get("success") is True and result.get("error") is None
                        and self.signed_in())
        self._request("account/login/cancel", {"loginId": login_id})
        return False

    def logout(self) -> bool:
        self._request("account/logout")
        return self._account() is None

    def solve(self, original: str) -> str:
        if original != ORIGINAL:
            raise RuntimeError("Expected original sample")
        prompt = ("Fix shipping.py so shipping is free starting at exactly 100 GEL (10000 tetri) "
                  "and for all higher totals. Change only the comparison operator. Preserve every "
                  "other character and newline. Return only the entire corrected Python file as plain "
                  "text, with no Markdown or explanation. Do not use tools.\n\n" + original)
        with self.turn(prompt) as events:
            answer = None
            for method, params, _ in events:
                if method not in ("item/started", "item/completed"):
                    continue
                item = _object(params.get("item"))
                if item.get("type") not in ("userMessage", "reasoning", "agentMessage"):
                    raise RuntimeError("Unexpected Codex tool or item")
                if method == "item/completed" and item.get("type") == "agentMessage":
                    if item.get("phase") in ("final_answer", None):
                        answer = item.get("text")
            return _file(answer)

    @contextmanager
    def turn(self, prompt, *, tools=None, base=None, developer=None, cancel=None):
        """Yield one stream which ends normally only on matching turn success."""
        def check_cancel():
            if cancel is not None and cancel.is_set():
                raise InterruptedError()

        check_cancel()
        if not self.signed_in():
            raise RuntimeError("Expected ChatGPT sign-in")
        check_cancel()
        options = {
            "ephemeral": True, "sandbox": "read-only", "approvalPolicy": "never",
        }
        if tools is not None:
            options.update(isolatedDynamicTools=True, environments=[], dynamicTools=tools,
                           baseInstructions=base, developerInstructions=developer)
        result = self._request("thread/start", options)
        thread = _object(result.get("thread"))
        sandbox = _object(result.get("sandbox"))
        if (thread.get("ephemeral") is not True or result.get("approvalPolicy") != "never"
                or (tools is not None and result.get("isolatedDynamicTools") is not True)
                or sandbox.get("type") != "readOnly" or sandbox.get("networkAccess", False) is not False):
            raise RuntimeError("Unexpected Codex thread permissions")
        thread_id = _identifier(thread.get("id"))
        check_cancel()
        result = self._request("turn/start", {
            "threadId": thread_id, "approvalPolicy": "never", "sandboxPolicy": READ_ONLY,
            "input": [{"type": "text", "text": prompt}],
        })
        turn = _object(result.get("turn"))
        if turn.get("status") != "inProgress" or turn.get("error") is not None:
            raise RuntimeError("Codex turn did not start")
        turn_id = _identifier(turn.get("id"))
        try:
            yield self._events(thread_id, turn_id, cancel, tools is not None)
        except TurnFailed:
            raise
        except Exception:
            try:
                self._request("turn/interrupt", {"threadId": thread_id, "turnId": turn_id})
            except Exception:
                self.server.kill()
            raise

    def _events(self, thread_id, turn_id, cancel, allow_tools):
        deadline = time.monotonic() + (PROJECT_TIMEOUT if allow_tools else TURN_TIMEOUT)
        while (msg := self._receive(deadline, cancel, allow_tools)) is not None:
            method = msg.get("method")
            if method not in ("item/started", "item/completed", "turn/completed",
                              "item/tool/call", "item/agentMessage/delta"):
                continue
            params = _object(msg.get("params"))
            if method == "item/tool/call" and (
                    not allow_tools or params.get("threadId") != thread_id or params.get("turnId") != turn_id):
                raise RuntimeError("Unexpected Codex tool request")
            if params.get("threadId") != thread_id:
                continue
            if method == "turn/completed":
                turn = _object(params.get("turn"))
                if turn.get("id") != turn_id:
                    continue
                if turn.get("status") != "completed" or turn.get("error") is not None:
                    raise TurnFailed("Codex turn failed")
                return
            if params.get("turnId") == turn_id:
                yield method, params, msg.get("id")
        if cancel is not None and cancel.is_set():
            raise InterruptedError()
        raise RuntimeError("Codex turn timed out")

    def reply_tool(self, request_id, success, text):
        self._send({"id": request_id, "result": {
            "success": success, "contentItems": [{"type": "inputText", "text": text}],
        }})
