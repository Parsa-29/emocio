"""Offline migration of selected Claude and Codex project files. Python 3.11+."""
import argparse
import difflib
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import tempfile
import tomllib
import unicodedata

# Only the unprivileged guest launcher marks a shared Unix group.
SHARED_PROJECT = (__file__ == "/run/emocio/harness.py"
                  and os.environ.get("EMOCIO_SHARED_PROJECT") == "1" and os.geteuid() != 0)
LIMIT = 224 * 1024
# Also fit the Mac CLI archive, reserving one entry for the manifest.
FILE_COUNT = 255
TOTAL_LIMIT = 4 * 1024 * 1024
CONFIGS = {".mcp.json", ".claude/settings.json", ".claude/mcp.json", ".codex/config.toml"}
SKILLS = (".claude/skills/", ".agents/skills/", ".codex/skills/", "skills/")
IGNORED = {"node_modules", "build", "dist", "venv", "__pycache__", "cache", "sessions",
           "history", "logs", "projects", "transcripts", "credentials", "backups", "tmp"}
REVIEW = "emocio-review/"
RUNTIMES = {"node": "node", "npm": "npm", "npx": "npm", "pnpm": "pnpm", "bun": "bun",
            "python3": "python3", "uv": "uv", "uvx": "uv", "docker": "docker"}
MAC = re.compile(r"/(?:Users|Applications|System|opt/homebrew)/|\b(?:osascript|pbcopy|pbpaste|xcrun)\b")
REFERENCE = re.compile(r"\]\((?:\./)?((?:references|scripts|assets)/[A-Za-z0-9_./-]{1,158})(?:#[^)\s]*)?\)")
NAME = re.compile(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,79}")
ENV = re.compile(r"[a-zA-Z_][a-zA-Z0-9_]{0,79}")
SENSITIVE = re.compile(r"(?i)(^|[._-])(auth|cookies?|credentials?|secrets?|tokens?|passwords?|"
                       r"id_rsa|id_ed25519|api[_-]?keys?)([._-]|$)")
SECRET = re.compile(
    r"(?i)-----BEGIN [^\n]*PRIVATE KEY|\bBearer\s+\S+|\b(?:sk-|gh[pousr]_|github_pat_|AKIA)\S{8,}|"
    r"(?:token|secret|password|cookie|authorization|api[_-]?key)['\"]?\s*[:=]\s*\S|"
    r"https?://[^/\s]+@|[?&](?:key|signature|token)=")


class Refused(ValueError):
    """A fixed diagnostic that contains no source data."""


def require(check, reason="invalid data or unsupported format"):
    if not check:
        raise Refused(reason)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def encoded(data):
    return json.dumps(data, sort_keys=True, ensure_ascii=False).encode()


def parse(data):
    def unique(pairs):
        result = dict(pairs)
        require(len(result) == len(pairs))
        return result
    result = json.loads(data, object_pairs_hook=unique)
    require(isinstance(result, dict))
    return result


def read(path):
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW), "rb") as source:
        info = os.fstat(source.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= LIMIT,
                "expected a bounded regular file without links")
        data = source.read(LIMIT + 1)
    require(len(data) == info.st_size)
    return data


def root(path):
    require(not path.is_symlink() and path.is_dir(), "select an existing directory without links")
    return path.resolve(strict=True)


def child(folder, name):
    require(name and name not in (".", "..") and "/" not in name)
    path = folder / name
    require(not path.is_symlink(), "refusing symbolic link")
    return path


def separate(a, b):
    require(not a.is_relative_to(b) and not b.is_relative_to(a), "paths must be disjoint")


def kind(name):
    parts = name.split("/")
    if len(name) > 180 or len(parts) > 16 or any(
            not part or part.lower() in IGNORED or SENSITIVE.search(part) or part in (".", "..") or "\\" in part or
            (part.startswith(".") and (i or part not in (".claude", ".agents", ".codex"))) or
            not part.isprintable() for i, part in enumerate(parts)):
        return None
    if name.startswith(REVIEW):
        return "template" if len(parts) == 2 and NAME.fullmatch(parts[1]) and name.endswith(".json") else None
    for prefix in SKILLS:
        if name.startswith(prefix):
            tail = name[len(prefix):].split("/")
            if len(tail) >= 2 and NAME.fullmatch(tail[0]):
                if tail[1:] == ["SKILL.md"]:
                    return "skill"
                if name.endswith((".md", ".txt", ".csv", ".py", ".sh", ".js")):
                    return "resource"
            return None
    if name.startswith(".claude/agents/") and name.endswith(".md"):
        return "agent"
    if name.startswith(".codex/agents/") and name.endswith(".toml"):
        return "agent"
    if name in (".codex/AGENTS.md", ".claude/CLAUDE.md"):
        return "instruction"
    if not parts[0].startswith(".") and parts[-1] in ("AGENTS.md", "CLAUDE.md"):
        return "instruction"
    if name == "MEMORY.md" or (name.startswith((".claude/memory/", ".codex/memory/"))
                                   and name.endswith(".md")):
        return "memory"
    return None


def validate(name, data):
    category = kind(name)
    require(category is not None, "unexpected destination")
    text = data.decode("utf-8")
    require("\x00" not in text and not SECRET.search(text), "binary or possible credential")
    if category == "template":
        row = parse(text)
        require(row["enabled"] is False and NAME.fullmatch(row["id"]))
        if row["kind"] == "mcp":
            require(set(row) - {"runtime"} == {"id", "enabled", "kind", "transport", "environment", "review"})
            if "runtime" in row:
                require(row["transport"] == "local" and row["runtime"] in RUNTIMES.values())
            require(row["transport"] in ("macos", "remote", "local"))
            require(isinstance(row["environment"], list) and all(ENV.fullmatch(k) for k in row["environment"]))
            require(isinstance(row["review"], list) and set(row["review"]) <=
                    {"command", "cwd", "args", "url", "headers", "env", "auth"})
        else:
            require(set(row) == {"id", "enabled", "kind"} and row["kind"] in ("hooks", "command"))
    elif category == "agent" and name.endswith(".toml"):
        agent = tomllib.loads(text)
        require(set(agent) <= {"name", "description", "developer_instructions", "model", "model_reasoning_effort"}
                and all(isinstance(v, str) for v in agent.values()), "unsupported agent settings")
    elif category in ("agent", "skill"):
        require(not re.search(r"(?im)^\s*(?:hooks|mcpServers)\s*:|^\s*!\s*[`]", text),
                "embedded actions need manual review")


def templates(name, config):
    servers = config.get("mcp_servers" if name.endswith(".toml") else "mcpServers", {})
    require(isinstance(servers, dict))
    for label, server in servers.items():
        require(NAME.fullmatch(label) and isinstance(server, dict))
        env = server.get("env", {})
        variables = server.get("env_vars", [])
        require(isinstance(env, dict) and isinstance(variables, list))
        keys = set(env)
        for variable in variables:
            if isinstance(variable, dict):
                require(set(variable) <= {"name", "source"})
                variable = variable["name"]
            keys.add(variable)
        if "bearer_token_env_var" in server:
            keys.add(server["bearer_token_env_var"])
        require(all(ENV.fullmatch(k) for k in keys))
        args = server.get("args", [])
        require(isinstance(args, list) and all(isinstance(arg, str) for arg in args))
        require(("url" in server) != ("command" in server))
        endpoint = server.get("url", server.get("command"))
        require(isinstance(endpoint, str) and endpoint.strip())
        require(isinstance(server.get("cwd", ""), str))
        mac = any(MAC.search(s) or s in ("open", "/usr/bin/open")
                  for s in [endpoint, server.get("cwd", ""), *args])
        review = set(server) & {"command", "cwd", "args", "url", "headers", "env"}
        if keys or "http_headers" in server:
            review.add("auth")
        transport = "macos" if mac else "remote" if "url" in server else "local"
        row = dict(id=label, kind="mcp", enabled=False, environment=sorted(keys),
                   transport=transport, review=sorted(review))
        if transport == "local" and endpoint in RUNTIMES:
            row["runtime"] = RUNTIMES[endpoint]
        yield row
    if "hooks" in config:
        require(isinstance(config["hooks"], dict))
        yield dict(kind="hooks", id="hooks", enabled=False)


def check_names(names):
    seen = {}
    for name in names:
        for prefix in [Path(name), *Path(name).parents]:
            key = unicodedata.normalize("NFC", str(prefix)).casefold()
            require(seen.setdefault(key, prefix) == prefix, "case or normalization collision")
        require(all(str(parent) not in names for parent in Path(name).parents), "file/directory collision")


def pair_id(left, right):
    return digest(encoded([str(left), str(right)]))


def manifest(files, pair=None):
    check_names(files)
    hashes = {name: digest(data) for name, data in files.items()}
    obj = dict(version=1, files=hashes)
    if pair is not None:
        obj["pair"] = pair
    document = encoded(obj)
    require(len(files) <= FILE_COUNT and len(document) <= LIMIT
            and len(document) + sum(map(len, files.values())) <= TOTAL_LIMIT,
            "exceeds transfer budget")
    return document


def resources(name, data):
    for link in REFERENCE.findall(data.decode()):
        path = name.rsplit("/", 1)[0] + "/" + link
        if kind(path) == "resource":
            yield path


def integration(name, row):
    status = {"macos": "incompatible with Linux", "remote": "review service and sign in",
              "local": "review Linux command and dependencies"}[row["transport"]]
    return dict(**row, template=name, status=status)


def compatibility(files):
    """Only inspect a verified stage. Never look up a command supplied by a project."""
    skills, integrations = [], []
    for name, data in sorted(files.items()):
        if kind(name) == "skill":
            prefix = name.rsplit("/", 1)[0] + "/"
            support = [k for k in files if k.startswith(prefix) and k != name]
            missing = sorted(set(resources(name, data)) - files.keys())
            mac = any(MAC.search(files[k].decode()) for k in [name, *support])
            status = "macOS dependencies" if mac else "missing resources" if missing else "review"
            skills.append(dict(path=name, resources=len(support), missing=missing, status=status))
        elif kind(name) == "template":
            row = parse(data)
            if row["kind"] == "mcp":
                result = integration(name, row)
                tool = row.get("runtime")
                result["missing"] = [tool] if tool and not shutil.which(tool) else []
                if result["missing"]:
                    result["status"] = "missing local tool"
                integrations.append(result)
    return dict(skills=skills, integrations=integrations, environment="guest" if SHARED_PROJECT else "host")


def discover(folder, includes, sync=False, with_references=False):
    files, errors, configs, review = {}, {}, [], {}
    selected = set(includes)
    require(all(kind(name) in ("resource", "agent", "memory") for name in selected),
            "unsupported --include path")

    def add(name, data):
        validate(name, data)
        require(name not in files or files[name] == data, "conflicting templates")
        files[name] = data
        require(len(files) <= FILE_COUNT and sum(map(len, files.values())) <= TOTAL_LIMIT,
                "exceeds transfer budget")

    def fail(error):
        raise error

    for parent, dirs, entries in os.walk(folder, onerror=fail):
        base = Path(parent)
        dirs[:] = sorted(d for d in dirs if d not in IGNORED and
                         (not d.startswith(".") or base == folder and d in (".claude", ".agents", ".codex")))
        for d in dirs:
            require(not (base / d).is_symlink(), "linked directory in selected tree")
        for entry in sorted(entries):
            path = base / entry
            name = str(path.relative_to(folder))
            try:
                if name in CONFIGS and not sync:
                    configs.append(name)
                    data = read(path).decode()
                    config = tomllib.loads(data) if name.endswith(".toml") else parse(data)
                    for row in templates(name, config):
                        identity = digest(encoded([name, row["id"]]))[:16]
                        path = REVIEW + row["kind"] + "-" + identity + ".json"
                        add(path, encoded(row))
                        review[path] = name
                elif name.startswith((".claude/commands/", ".claude/hooks/")) and not sync:
                    action = "command" if "/commands/" in name else "hooks"
                    identity = digest(name.encode())[:16]
                    path = REVIEW + action + "-" + identity + ".json"
                    add(path, encoded(dict(id=identity, kind=action, enabled=False)))
                    review[path] = name
                elif kind(name) in ("instruction", "skill", "template") or name in selected:
                    add(name, read(path))
            except (ValueError, OSError, KeyError, TypeError, RecursionError):
                errors[name] = "invalid, unsafe or unsupported file"
    if not sync:
        for name in selected - files.keys():
            errors[name] = "missing or rejected selection"
    links = {path for name, data in files.items() if kind(name) == "skill"
             for path in resources(name, data)}
    if with_references:
        require(len(links) <= FILE_COUNT, "too many referenced files")
        for path in sorted(links - files.keys()):
            try:
                add(path, read(target(folder, path)))
            except (ValueError, OSError):
                errors[path] = "missing or rejected reference"
    manifest(files)
    portable = {path: kind(path) for path in files if kind(path) != "template"}
    integrations = []
    for path in sorted(files.keys() - portable.keys()):
        row = parse(files[path])
        if row["kind"] == "mcp":
            integrations.append(integration(path, row))
    return files, dict(files=sorted(files), configurations=sorted(configs), review=review,
                       portable=portable, integrations=integrations, errors=errors,
                       missing_resources=sorted(links - files.keys()))


def stage(folder, files):
    require(files, "no selected files")
    target = root(folder.parent) / folder.name
    document = manifest(files)
    target.mkdir(mode=0o700)
    try:
        payload = target / "payload"
        payload.mkdir(mode=0o700)
        for data in files.values():
            (payload / (digest(data) + ".txt")).write_bytes(data)
        (target / "harness.json").write_bytes(document)
    except OSError:
        # No valid manifest exists until every payload has been written.
        raise Refused("staging failed, discard the incomplete directory") from None


def hashes(data, pair=None):
    obj = parse(data)
    if pair is not None:
        require(obj.pop("pair", None) == pair, "baseline belongs to another pair")
    require(set(obj) == {"version", "files"} and type(obj["version"]) is int
            and obj["version"] == 1 and isinstance(obj["files"], dict))
    rows = obj["files"]
    require(len(rows) <= FILE_COUNT and all(kind(k) and re.fullmatch("[0-9a-f]{64}", v) for k, v in rows.items()))
    check_names(rows)
    return rows


def verify(folder):
    require(not folder.is_symlink(), "linked stage")
    document = read(child(folder, "harness.json"))
    rows = hashes(document)
    size = len(document)
    payload = child(folder, "payload")
    require(rows and {p.name for p in folder.iterdir()} == {"harness.json", "payload"})
    require({p.name for p in payload.iterdir()} == {h + ".txt" for h in rows.values()})
    files = {}
    for name, expected in rows.items():
        data = read(child(payload, expected + ".txt"))
        size += len(data)
        require(size <= TOTAL_LIMIT, "exceeds transfer budget")
        require(digest(data) == expected, "payload checksum mismatch")
        validate(name, data)
        files[name] = data
    manifest(files)
    return files


class Sessions:
    """Each reviewed integration has its own volatile handle from a trusted adapter."""
    def __init__(self, adapter):
        self.adapter = adapter
        self.handles = {}

    def login(self, name):
        require(name not in self.handles, "revoke the existing session first")
        self.handles[name] = self.adapter.login(name)

    def probe(self, name):
        return name in self.handles and self.adapter.probe(name, self.handles[name])

    def revoke(self, name):
        self.adapter.revoke(self.handles[name])
        del self.handles[name]

    def close(self):
        for name in list(self.handles):
            self.revoke(name)


def target(folder, name):
    for part in name.split("/"):
        require(not folder.exists() or folder.is_dir(), "file blocks destination directory")
        folder = child(folder, part)
    return folder


def current(path):
    return read(path) if path.exists() else None


def publish(path, before, after):
    require(current(path) == before, "destination changed")
    if after is None:
        path.unlink()
        return
    missing = []
    parent = path.parent
    while not parent.exists():
        missing.append(parent)
        parent = parent.parent
    for folder in reversed(missing):
        folder.mkdir(mode=0o700)
        if SHARED_PROJECT:
            folder.chmod(0o2770)
    fd, name = tempfile.mkstemp(dir=path.parent)
    temporary = Path(name)
    try:
        with os.fdopen(fd, "wb") as tmp:
            tmp.write(after)
            if SHARED_PROJECT:
                os.fchmod(tmp.fileno(), 0o660)
        if before is None:
            os.link(temporary, path)  # Atomic creation, never replace an unexpected file.
        else:
            require(current(path) == before, "destination changed")
            os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def skill_conflicts(names, right):
    """One skill identity must map to one directory across both profiles."""
    locations = {}
    for name in names:
        if kind(name) not in ("skill", "resource"):
            continue
        prefix = next(p for p in SKILLS if name.startswith(p))
        label = name[len(prefix):].split("/")[0]
        locations.setdefault(label.casefold(), set()).add(prefix + label)
    if locations:
        for prefix in SKILLS:
            directory = target(right, prefix.rstrip("/"))
            if directory.is_dir():
                for path in directory.iterdir():
                    key = path.name.casefold()
                    if key in locations:
                        locations[key].add(prefix + path.name)
    return sorted(p for paths in locations.values() if len(paths) > 1 for p in paths)


def plan(args, left, right, a, b, base=None, previous=None):
    changes, conflicts, diffs = {}, [], {}
    writes = []
    merged = {}
    names = a.keys() | b.keys() | (base or {}).keys()
    check_names(names)
    conflicts.extend(skill_conflicts(a.keys() | b.keys(), right))
    for name in sorted(names):
        old, new = b.get(name), a.get(name)
        if old == new:
            if new is not None:
                merged[name] = new
            continue
        side = "right"
        if base is None:
            if old is not None:
                conflicts.append(name)
        else:
            shared = base.get(name)
            if (digest(new) if new is not None else None) == shared:
                old, new = new, old
                side = "left"
            elif (digest(old) if old is not None else None) != shared:
                conflicts.append(name)
        if args.diff and kind(name) == "instruction":
            diffs[name] = "".join(difflib.unified_diff(
                (old or b"").decode().splitlines(True), (new or b"").decode().splitlines(True),
                fromfile="current/" + name, tofile="proposed/" + name))
        if name in conflicts:
            continue
        if new is not None:
            merged[name] = new
        changes[name] = ("delete " if new is None else "write ") + side
        writes.append((left if side == "left" else right, name, old, new))
    report = dict(changes=changes, conflicts=conflicts, diff=diffs)
    if conflicts:
        return report
    for folder, name, old, _ in writes:
        require(current(target(folder, name)) == old, "destination changed")
    approval = digest(encoded([args.command, str(left), str(right), str(getattr(args, "base", "")),
                               digest(manifest(a)), digest(manifest(b)), base, changes]))
    report["approval"] = approval
    updated = manifest(merged, pair_id(left, right)) if base is not None else None
    if args.apply is None:
        return report
    require(args.apply == approval, "approval is stale or invalid")
    require(args.allow_delete or all(new is not None for _, _, _, new in writes),
            "deletion requires --allow-delete")
    if base is not None:
        require(current(args.base) == previous, "baseline changed")
    for folder, name, old, new in writes:
        publish(target(folder, name), old, new)
    for folder, name, _, new in writes:
        require(current(target(folder, name)) == new, "verification failed")
    if base is not None and previous != updated:
        publish(args.base, previous, updated)
    report["applied"] = len(writes)
    return report


def run(args):
    left = root(args.source)
    if args.command in ("scan", "stage"):
        files, report = discover(left, args.include, with_references=args.with_references)
        if args.command == "stage" and not report["errors"]:
            separate(left, args.output.resolve())
            stage(args.output, files)
        return report
    if args.command == "compatibility":
        return compatibility(verify(left))
    if args.command == "auth":
        integrations = []
        for name, data in verify(left).items():
            if kind(name) == "template":
                row = parse(data)
                if row["kind"] == "mcp":
                    integrations.append(dict(**row, template=name, status="sign-in required"))
        return dict(integrations=integrations)
    right = root(args.destination)
    separate(left, right)
    if args.command == "check":
        files = verify(left)
        for name, expected in files.items():
            path = target(right, name)
            require(current(path) == expected, "missing or changed destination")
            if SHARED_PROJECT:
                # acproject, accodex and acclaude use the same primary group.
                for item in [path, *path.parents]:
                    info = item.stat()
                    mode = 0o040 if item == path else 0o050
                    require(info.st_gid == os.getegid() and info.st_mode & mode == mode
                            and not info.st_mode & 0o007, "unsafe shared project permissions")
                    if item == right:
                        break
        return dict(verified=sorted(files), shared_group=SHARED_PROJECT)
    if args.command == "import":
        files = verify(left)
        existing = {}
        for name in files:
            data = current(target(right, name))
            if data is not None:
                validate(name, data)
                existing[name] = data
        return plan(args, left, right, files, existing)
    args.base = child(root(args.base.parent), args.base.name)
    separate(left, args.base)
    separate(right, args.base)
    previous = current(args.base)
    base = {} if previous is None else hashes(previous, pair_id(left, right))
    includes = set(args.include) | {k for k in base if kind(k) in ("agent", "memory", "resource")}
    a, first = discover(left, includes, sync=True)
    b, second = discover(right, includes, sync=True)
    if first["errors"] or second["errors"]:
        return dict(errors=dict(left=first["errors"], right=second["errors"]))
    return plan(args, left, right, a, b, base, previous)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="command", required=True)
    for command in ("scan", "stage", "compatibility", "auth", "import", "check", "sync"):
        action = actions.add_parser(command)
        action.add_argument("source", type=Path)
        if command in ("scan", "stage", "sync"):
            action.add_argument("--include", action="append", default=[], metavar="RELATIVE_PATH")
        if command in ("scan", "stage"):
            action.add_argument("--with-references", action="store_true")
        if command == "stage":
            action.add_argument("output", type=Path)
        if command in ("import", "check", "sync"):
            action.add_argument("destination", type=Path)
        if command in ("import", "sync"):
            action.add_argument("--apply", metavar="APPROVAL")
            action.add_argument("--diff", action="store_true")
            action.set_defaults(allow_delete=False)
        if command == "sync":
            action.add_argument("base", type=Path)
            action.add_argument("--allow-delete", action="store_true")
    args = parser.parse_args(argv)
    try:
        report = run(args)
    except Refused as error:
        report = {"errors": str(error)}
    except (ValueError, TypeError, KeyError, OSError, RecursionError):
        report = {"errors": "invalid input, filesystem error or unsafe path"}
    print(json.dumps(report, sort_keys=True))
    return int(bool(report.get("errors") or report.get("conflicts")))


if __name__ == "__main__":
    raise SystemExit(main())
