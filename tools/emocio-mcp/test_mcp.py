"""Exercise real stdio subprocesses with disposable projects and no account."""
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import tomllib
import unittest


class LocalMcp(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.project = self.root / "projects/shop"
        self.project.mkdir(parents=True)
        self.active = self.project.parent / ".active"
        self.active.write_text("shop\n")
        self.state = self.root / "acmcp"
        self.state.mkdir(mode=0o750)
        server = Path(__file__).with_name("mcp.py")
        self.assertTrue(server.is_file(), "guest MCP entry point missing")
        # Give a disposable copy the same fixed paths as the packaged guest.
        self.script = self.root / "mcp.py"
        self.script.write_text(server.read_text().replace('"/projects"', repr(str(self.project.parent)))
                               .replace('"/run/acmcp"', repr(str(self.state)))
                               .replace('"/run/emocio/python3"', repr(sys.executable)))
        # Fake Unix users only in the disposable script. The packaged server
        # consults pwd using its effective UID, never the client environment.
        self.script.write_text(self.script.read_text().replace(
            "pwd.getpwuid(os.geteuid()).pw_name", "os.environ.get('TEST_ACCOUNT', 'acproject')"))
        self.cmd = [sys.executable, "-I", "-S", "-B", str(self.script)]
        self.env = {"PATH": str(self.root) + ":/usr/bin:/bin", "HOME": str(self.root)}

    def cli(self, *args, ok=True):
        run = subprocess.run([*self.cmd, *args], cwd=self.project, env=self.env, text=True,
                             input="", capture_output=True, timeout=8)
        self.assertEqual(run.returncode == 0, ok, run)
        self.assertNotIn("Traceback", run.stderr)
        return json.loads(run.stdout) if ok else None

    def rpc(self, method, params=None, notify=False):
        message = dict(jsonrpc="2.0", method=method, params=params or {})
        if not notify:
            message["id"] = 1
        self.pipe.stdin.write(json.dumps(message) + "\n")
        self.pipe.stdin.flush()
        if not notify:
            return json.loads(self.pipe.stdout.readline())

    def connect(self):
        self.pipe = subprocess.Popen([*self.cmd, "serve"], cwd=self.project, env=self.env,
                                     text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        self.addCleanup(self.pipe.communicate, timeout=4)
        self.assertIn("error", self.rpc("tools/list"))
        init = self.rpc("initialize", {"clientInfo": {"name": "test", "version": "1"},
                                       "capabilities": {}, "protocolVersion": "2025-06-18"})
        self.assertIn("tools", init["result"]["capabilities"])
        self.rpc("notifications/initialized", notify=True)

    def call(self, name):
        result = self.rpc("tools/call", {"name": name})["result"]
        self.assertFalse(result.get("isError"), result)
        return json.loads(result["content"][0]["text"])

    def test_explicit_probe_and_disable(self):
        self.assertFalse(self.cli("status")["enabled"])
        self.cli("enable")
        self.cli("probe", ok=False)
        self.cli("enable", "--confirm")
        report = self.cli("probe")
        self.assertEqual(report["tools/call"], "device_status")
        self.assertEqual(report["project"], "shop")
        self.assertEqual(set(report["tools/list"]), {"device_status", "list_projects",
                                                     "git_diff", "task_status"})
        self.connect()
        self.assertEqual(self.call("list_projects"), {"projects": ["shop"]})
        for params in [{"name": "run_task"}, {"name": "shell"}, {"name": "git_diff",
                        "arguments": {"path": ".."}}, {"name": "device_status", "arguments": []}]:
            self.assertIn("error", self.rpc("tools/call", params))
        self.cli("disable")
        self.cli("probe", ok=False)
        self.cli("enable", "--confirm")
        self.assertIn("error", self.rpc("tools/list"))

    def test_active_file_replacement_invalidates_grant_even_for_same_name(self):
        self.cli("enable", "--confirm")
        replacement = self.active.with_suffix(".new")
        replacement.write_text("shop\n")
        replacement.replace(self.active)
        self.cli("probe", ok=False)

    def test_session_limited_to_active_project(self):
        self.cli("enable", "--confirm")
        self.connect()
        (self.project.parent / "other").mkdir()
        self.active.write_text("other\n")
        self.assertIn("error", self.rpc("tools/call", {"name": "device_status"}))
        self.cli("probe", ok=False)
        self.cli("disable")
        self.active.write_text("../shop\n")
        self.cli("enable", "--confirm", ok=False)
        (self.project.parent / "alias").symlink_to(self.project)
        self.active.write_text("alias\n")
        self.cli("enable", "--confirm", ok=False)

    def test_exclusive_demo_marker(self):
        self.cli("enable", "--confirm", "--demo")
        self.connect()
        self.assertEqual(self.call("task_status")["state"], "idle")
        self.assertIn("error", self.rpc("tools/call", {"name": "run_task",
                                                       "arguments": {"command": "echo"}}))
        marker = self.project / "MCP-TEST.txt"
        outside = self.root / "outside"
        marker.symlink_to(outside)
        self.assertTrue(self.rpc("tools/call", {"name": "run_task"})["result"]["isError"])
        self.assertFalse(outside.exists())
        marker.unlink()
        self.call("run_task")
        self.assertEqual(marker.read_bytes(), b"Emocio MCP demo\n")
        self.assertEqual(self.call("task_status")["state"], "completed")
        self.assertTrue(self.rpc("tools/call", {"name": "run_task"})["result"]["isError"])

    def test_git_index_summary_does_not_execute_filters_or_echo_files(self):
        git = self.project / ".git"
        git.mkdir()
        (git / "config").write_text('[core]\n fsmonitor = touch TRIGGER\n')
        oid = hashlib.sha1(b"blob 1\x00x").digest()
        entries = b""
        for name in (b".env", b"changed", b"gone", b"same", b"sub/data"):
            entry = struct.pack(">24xI12x20sH", 0o100644, oid, len(name)) + name
            entries += entry + bytes(8 - len(entry) % 8)
        header = struct.pack(">4sII", b"DIRC", 2, 5)
        (git / "index").write_bytes(header + entries + hashlib.sha1(header + entries).digest())
        (self.project / "changed").write_text("SYNTHETIC")
        (self.project / "same").write_text("x")
        (self.project / "sub").symlink_to(self.root)
        self.cli("enable", "--confirm")
        self.connect()
        self.assertEqual(self.call("git_diff"), dict(modified=1, deleted=1, skipped=2))
        self.assertFalse((self.project / "TRIGGER").exists())

    def test_interactive_cli_overrides_only_when_enabled(self):
        for agent in ("claude", "codex"):
            stub = self.root / agent
            stub.write_text("#!" + sys.executable + "\nimport json,sys\nprint(json.dumps(sys.argv[1:]))\n")
            stub.chmod(0o700)
            self.env["TEST_ACCOUNT"] = "ac" + agent
            self.assertEqual(self.cli("run", agent), [])
        self.env.pop("TEST_ACCOUNT")
        self.cli("enable", "--confirm")
        self.cli("run", "claude", ok=False)
        self.env["TEST_ACCOUNT"] = "acclaude"
        self.cli("disable", ok=False)
        self.cli("enable", "--confirm", "--demo", ok=False)
        self.cli("run", "codex", ok=False)
        claude = self.cli("run", "claude")
        self.assertEqual(claude[:2], ["--strict-mcp-config", "--mcp-config"])
        spec = json.loads(claude[2])["mcpServers"]["emocio"]
        self.env["TEST_ACCOUNT"] = "accodex"
        codex = self.cli("run", "codex")
        self.assertEqual(codex[0], "-c")
        config = tomllib.loads(codex[1])["mcp_servers"]["emocio"]
        self.assertEqual(spec["args"], config["args"])
        self.assertEqual(config["args"][:5], ["-I", "-S", "-B", str(self.script), "serve"])
        self.env.pop("TEST_ACCOUNT")
        self.cli("disable")
        self.env["TEST_ACCOUNT"] = "accodex"
        self.cli(*spec["args"][4:], ok=False)
        self.assertEqual(self.cli("run", "codex"), [])
