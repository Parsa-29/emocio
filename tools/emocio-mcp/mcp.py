"""Local Emocio stdio tools. Only acproject can publish a grant in tmpfs."""
import hashlib
import json
import os
from pathlib import Path
import pwd
import re
import stat
import struct
import subprocess
import sys
import tempfile


PROJECTS = Path("/projects")
STATE = Path("/run/acmcp")
GRANT = STATE / "grant"
PYTHON = "/run/emocio/python3"
PROTOCOL = "2025-06-18"
TOOLS = {
    "device_status": "Check the local guest and its selected project.",
    "list_projects": "List the single project authorized for this session.",
    "task_status": "Check the fixed MCP demo marker in this project.",
    "git_diff": "Count modified and deleted regular files against Git index v2. Excludes hidden paths.",
    "run_task": "Create MCP-TEST.txt with fixed demo text once. Never overwrite a file.",
}
MARKER = "MCP-TEST.txt"
DEMO = b"Emocio MCP demo\n"
DIRECTORY = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW


def require(condition):
    if not condition:
        raise ValueError("refused")


def read(name, limit, parent=None):
    fd = os.open(name, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=parent)
    with os.fdopen(fd, "rb") as source:
        info = os.fstat(fd)
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= limit)
        data = source.read(limit + 1)
        require(len(data) == info.st_size)
        return data


def selection():
    active = (PROJECTS / ".active").lstat()
    name = read(PROJECTS / ".active", 65).decode("ascii").removesuffix("\n")
    require(re.fullmatch("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}", name))
    info = (PROJECTS / name).lstat()
    require(stat.S_ISDIR(info.st_mode))
    return dict(project=name, device=info.st_dev, inode=info.st_ino,
                active_inode=active.st_ino, active_time=active.st_ctime_ns)


def grant():
    try:
        data = json.loads(read(GRANT, 1024))
        require(isinstance(data, dict) and data["selection"] == selection()
                and type(data["demo"]) is bool and re.fullmatch("[0-9a-f]{32}", data["generation"]))
        return data
    except (OSError, ValueError, KeyError, TypeError):
        return None


def names(session):
    return [key for key in TOOLS if key != "run_task" or session["demo"]]


def enable(demo, confirm):
    selected = selection()
    session = dict(selection=selected, demo=demo, generation=os.urandom(16).hex())
    if confirm:
        fd, tmp = tempfile.mkstemp(dir=STATE)
        try:
            with os.fdopen(fd, "w") as output:
                json.dump(session, output)
                os.fchmod(fd, 0o640)
            os.replace(tmp, GRANT)
        finally:
            Path(tmp).unlink(missing_ok=True)
    return dict(project=selected["project"], tools=names(session), confirmed=confirm,
                clients=["claude", "codex"], transport="stdio")


def tracked_file(root, parts, limit):
    folder = os.dup(root)
    try:
        for part in parts[:-1]:
            child = os.open(part, DIRECTORY, dir_fd=folder)
            os.close(folder)
            folder = child
        return read(parts[-1], limit, folder)
    finally:
        os.close(folder)


def git_diff(root):
    # A project can install executable Git filters. Read only v2 SHA-1 index
    # entries and compare raw bytes without invoking Git or loading its config.
    index = tracked_file(root, [".git", "index"], 1024 * 1024)
    require(len(index) >= 32 and hashlib.sha1(index[:-20]).digest() == index[-20:])
    signature, version, count = struct.unpack_from(">4sII", index)
    require(signature == b"DIRC" and version == 2 and count <= 4096)
    offset, budget = 12, 16 * 1024 * 1024
    result = dict(modified=0, deleted=0, skipped=0)
    for _ in range(count):
        mode, oid, flags = struct.unpack_from(">24xI12x20sH", index, offset)
        end = index.index(b"\0", offset + 62)
        name = index[offset + 62:end]
        offset += (end - offset + 8) // 8 * 8
        require(offset <= len(index) - 20 and flags & 0xfff == min(len(name), 4095))
        parts = name.split(b"/")
        if (flags & 0xf000 or mode not in (0o100644, 0o100755) or len(parts) > 16
                or any(not part or part.startswith(b".") for part in parts)):
            result["skipped"] += 1
            continue
        try:
            data = tracked_file(root, parts, min(budget, 1024 * 1024))
            budget -= len(data)
            if hashlib.sha1(b"blob %d\0" % len(data) + data).digest() != oid:
                result["modified"] += 1
        except FileNotFoundError:
            result["deleted"] += 1
        except (OSError, ValueError):
            result["skipped"] += 1
    while offset < len(index) - 20:
        extension, size = struct.unpack_from(">4sI", index, offset)
        require(b"A" <= extension[:1] <= b"Z")
        offset += size + 8
    require(offset == len(index) - 20)
    return result


def invoke(session, name):
    selected = session["selection"]
    project = selected["project"]
    root = os.open(PROJECTS / project, DIRECTORY)
    try:
        info = os.fstat(root)
        require((info.st_dev, info.st_ino) == (selected["device"], selected["inode"]))
        if name == "device_status":
            return dict(device="local", project=project, demo=session["demo"])
        if name == "list_projects":
            return dict(projects=[project])
        if name == "git_diff":
            return git_diff(root)
        if name == "run_task":
            with os.fdopen(os.open(MARKER, os.O_CREAT | os.O_EXCL | os.O_WRONLY | os.O_NOFOLLOW,
                                   0o660, dir_fd=root), "wb") as marker:
                marker.write(DEMO)
        try:
            data = read(MARKER, len(DEMO), root)
            require(data == DEMO)
            return dict(state="completed")
        except FileNotFoundError:
            return dict(state="idle")
    finally:
        os.close(root)


def error(code, message):
    return {"error": dict(code=code, message=message)}


def serve(session):
    phase = "new"
    while line := sys.stdin.buffer.readline(65537):
        require(len(line) <= 65536)
        request_id = None
        try:
            request = json.loads(line)
            require(isinstance(request, dict) and request.get("jsonrpc") == "2.0")
            method = request["method"]
            if "id" not in request:
                if method == "notifications/initialized" and phase == "starting":
                    phase = "ready"
                continue
            require(type(request["id"]) in (int, str))
            request_id = request["id"]
            params = request.get("params", {})
            require(isinstance(params, dict))
            if grant() != session:
                response = error(-32001, "Access revoked")
            elif method == "initialize" and phase == "new":
                phase = "starting"
                response = dict(result=dict(protocolVersion=PROTOCOL, capabilities={"tools": {}},
                                            serverInfo=dict(name="emocio", version="1")))
            elif method == "ping":
                response = dict(result={})
            elif phase != "ready":
                response = error(-32002, "Initialize first")
            elif method == "tools/list":
                response = dict(result=dict(tools=[
                    dict(name=name, description=TOOLS[name],
                         inputSchema=dict(type="object", properties={}, additionalProperties=False),
                         annotations=dict(readOnlyHint=name != "run_task", openWorldHint=False))
                    for name in names(session)]))
            elif method == "tools/call":
                name = params["name"]
                require(name in names(session) and params.get("arguments", {}) == {}
                        and params.keys() <= {"name", "arguments", "_meta"})
                try:
                    result = invoke(session, name)
                    response = dict(result=dict(content=[dict(type="text", text=json.dumps(result))]))
                except (ValueError, OSError, struct.error):
                    response = dict(result=dict(isError=True, content=[
                        dict(type="text", text="Operation unavailable or unsafe")]))
            else:
                response = error(-32601, "Unknown method")
        except (KeyError, ValueError, TypeError, RecursionError):
            response = error(-32602, "Invalid request or arguments")
        print(json.dumps(dict(jsonrpc="2.0", id=request_id, **response)), flush=True)
        if grant() != session:
            return


def server_args(session):
    return ["-I", "-S", "-B", str(Path(__file__).resolve()), "serve", session["generation"]]


def launch(agent, session):
    argv = [agent]
    if session and Path.cwd() == PROJECTS / session["selection"]["project"]:
        args = server_args(session)
        if agent == "claude":
            config = dict(mcpServers=dict(emocio=dict(type="stdio", command=PYTHON, args=args)))
            argv += ["--strict-mcp-config", "--mcp-config", json.dumps(config)]
        else:
            argv += ["-c", "mcp_servers.emocio={command=" + json.dumps(PYTHON)
                     + ",args=" + json.dumps(args) + "}"]
    os.execvp(agent, argv)


def probe(session):
    messages = [
        dict(id=1, method="initialize", params=dict(protocolVersion=PROTOCOL, capabilities={},
             clientInfo=dict(name="emocio-probe", version="1"))),
        dict(method="notifications/initialized"),
        dict(id=2, method="tools/list"),
        dict(id=3, method="tools/call", params=dict(name="device_status", arguments={})),
    ]
    payload = "".join(json.dumps(dict(jsonrpc="2.0", **msg)) + "\n" for msg in messages)
    run = subprocess.run([PYTHON, *server_args(session)], text=True, input=payload,
                         capture_output=True, check=True, timeout=6)
    replies = [json.loads(line) for line in run.stdout.splitlines()]
    require([row["id"] for row in replies] == [1, 2, 3])
    listed = [tool["name"] for tool in replies[1]["result"]["tools"]]
    status = json.loads(replies[2]["result"]["content"][0]["text"])
    require(listed == names(session) and status["project"] == session["selection"]["project"])
    return {"tools/list": listed, "tools/call": "device_status", "project": status["project"]}


def main(args):
    account = pwd.getpwuid(os.geteuid()).pw_name
    if args in (["run", "claude"], ["run", "codex"]):
        require(account == "ac" + args[1])
        launch(args[1], grant())
    if args[:1] == ["serve"]:
        require(account in ("acproject", "acclaude", "accodex"))
    else:
        require(account == "acproject")
    if args == ["disable"]:
        GRANT.unlink(missing_ok=True)
        return {"enabled": False}
    if args[:1] == ["enable"]:
        require(set(args[1:]) <= {"--confirm", "--demo"})
        return enable("--demo" in args, "--confirm" in args)
    session = grant()
    if args == ["status"]:
        return dict(enabled=bool(session), tools=names(session) if session else [])
    require(session)
    if args == ["probe"]:
        return probe(session)
    require(args in (["serve"], ["serve", session["generation"]]))
    serve(session)


if __name__ == "__main__":
    try:
        report = main(sys.argv[1:])
        if report is not None:
            print(json.dumps(report))
    except (OSError, ValueError, KeyError, subprocess.SubprocessError):
        sys.exit("MCP disabled or unavailable. Select a project and review emocio mcp enable.")
