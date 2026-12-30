"""Offline, explicit file handoff. No project commands run during discovery or import."""
import argparse
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

# Reuse Emocio's GitHub text checks without loading code from the selected project.
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "lab/linux"))
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "harness"))
from github_repo import ASSIGNMENT, SECRET, SENSITIVE
import migrate as harness
import project_sync

MIB = 1024 * 1024
MAX_BYTES = 4 * MIB
MAX_ARCHIVE = 5 * MIB
CHUNK = 64 * 1024
EXCLUDE = {"node_modules", "venv", "vendor", "__pycache__", "target", "build", "dist",
           "cache", "caches", "coverage", "deriveddata", "pods", "env", "auth", "auth.json",
           "cookies", "cookies.sqlite", "logins.json", "chrome", "chromium", "firefox",
           "profiles", "browser", "default", "local storage", "login data", "sessions"}
BINARY = re.compile(r"\.(o|a|dylib|so|dll|exe|node|pyc|class|jar|apk|wasm|app|bin|zip|gz)$", re.I)
DOTENV = re.compile(r"(?:^|[._-])(?:dotenv|env)(?:[._-]|$)", re.I)
PART = re.compile(r"[a-zA-Z0-9_][a-zA-Z0-9_.-]*")
ENV = {"PATH": os.environ["PATH"], "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull,
       "GIT_ALLOW_PROTOCOL": "", "GIT_TERMINAL_PROMPT": "0", "GIT_NO_LAZY_FETCH": "1",
       "GIT_OPTIONAL_LOCKS": "0", "GIT_NO_REPLACE_OBJECTS": "1"}


class Refused(Exception):
    """Only fixed error messages are shown to the operator."""


def require(ok, message="invalid or unsafe package"):
    if not ok:
        raise Refused(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def safe(name):
    return (0 < len(name) <= 180 and not SECRET.search(name.encode("utf-8", "replace"))
            and all(PART.fullmatch(p) and not p.endswith(".") and p.lower() not in EXCLUDE
                    and not DOTENV.search(p) and not SENSITIVE.search(p)
                    and not BINARY.search(p) for p in name.split("/")))


def check_names(names, limit=256):
    require(1 <= len(names) <= limit and all(safe(n) for n in names), "select safe relative files")
    require(len(set(names)) == len(names), "duplicate paths")
    harness.check_names(set(names))


def check_text(data):
    require(len(data) <= MIB, "file exceeds limit")
    require(b"\0" not in data and not data.startswith((b"\x7fELF", b"MZ")), "binary")
    try:
        text = data.decode("utf-8")
    except UnicodeError:
        raise Refused("binary") from None
    require(not SECRET.search(data) and not ASSIGNMENT.search(data)
            and not harness.SECRET.search(text) and not re.search(rb"://[^/\s]+@", data),
            "possible credential")


def read(root, name, limit=MIB):
    """Open every component relative to an already opened directory, never through links."""
    flags = os.O_RDONLY | os.O_NOFOLLOW
    folder = os.open(root, flags | os.O_DIRECTORY)
    try:
        *parts, leaf = name.split("/")
        for part in parts:
            new = os.open(part, flags | os.O_DIRECTORY, dir_fd=folder)
            os.close(folder)
            folder = new
        fd = os.open(leaf, flags | os.O_NONBLOCK, dir_fd=folder)
        with os.fdopen(fd, "rb") as stream:
            info = os.fstat(fd)
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "links and devices excluded")
            require(info.st_size <= limit, "file exceeds limit")
            data = stream.read(limit + 1)
            require(len(data) == info.st_size, "file changed")
            return data
    finally:
        os.close(folder)


def walk(root):
    require(root.is_dir() and not root.is_symlink(), "choose a directory")
    for folder, dirs, files in os.walk(root):
        path = Path(folder)
        skipped = []
        for name in dirs.copy():
            if not safe(name) or (path / name).is_symlink():
                dirs.remove(name)
                skipped.append(name)
        yield path, files, skipped


def scan(root):
    return {"projects": sorted(str(path.relative_to(root)) for path, _, _ in walk(root)
                               if not (path / ".git").is_symlink()
                               and ((path / ".git").is_dir() or (path / ".git").is_file()))}


def plan(root):
    files, environment, incompatible, skipped = {}, set(), [], {}
    for path, names, excluded in walk(root):
        for leaf in names + excluded:
            name = str((path / leaf).relative_to(root))
            try:
                if leaf in names and re.fullmatch(r"\.env(?:\.[a-zA-Z0-9_.-]+)?", leaf):
                    data = read(root, name, CHUNK)
                    environment.update(m.decode() for m in re.findall(
                        rb"(?m)^[ \t]*(?:export[ \t]+)?([a-zA-Z_][a-zA-Z0-9_]*)[ \t]*=", data))
                require(safe(name) and leaf in names, "excluded")
                data = read(root, name)
                check_text(data)
                try:
                    project_sync.validate(name, data)
                except ValueError:
                    raise Refused("Android transfer policy") from None
                files[name] = len(data)
            except (OSError, Refused) as error:
                reason = str(error) if isinstance(error, Refused) else "unreadable or link"
                if ((reason == "binary" or BINARY.search(leaf)) and not SENSITIVE.search(leaf)
                        and not SECRET.search(name.encode("utf-8", "replace"))):
                    incompatible.append(name)
                skipped[reason] = skipped.get(reason, 0) + 1
    managers = {"package.json": "Node.js", "package-lock.json": "npm", "pnpm-lock.yaml": "pnpm",
                "bun.lock": "Bun", "requirements.txt": "Python", "pyproject.toml": "Python",
                "uv.lock": "uv", "Cargo.toml": "Rust", "go.mod": "Go"}
    return {"files": files, "bytes": sum(files.values()), "skipped": skipped,
            "incompatible": sorted(incompatible), "environment": sorted(environment),
            "reinstall": sorted({managers[Path(n).name] for n in files if Path(n).name in managers}),
            "authorization": ["Sign in separately for agents and private registries."]}


def git(root, *args, data=b""):
    command = ["git", "--literal-pathspecs", "-c", "core.fsmonitor=false",
               "-c", "core.hooksPath=/dev/null", "-c", "user.name=Emocio",
               "-c", "user.email=local@example.invalid", *args]
    result = subprocess.run(command, cwd=root, env=ENV, input=data, capture_output=True, timeout=15)
    require(not result.returncode, "Git failed, use a complete local checkout")
    return result.stdout


def git_layers(root, names):
    """Read only selected blobs. Never call status, diff, filters or checkout on the source."""
    require((root / ".git").is_dir() and not (root / ".git").is_symlink(), "need local .git")
    entries = {}
    for layer, args in (("head", ["ls-tree", "-z", "HEAD"]), ("index", ["ls-files", "-s", "-z"])):
        for row in git(root, *args, "--", *names).split(b"\0"):
            if not row:
                continue
            meta, path = row.decode().split("\t", 1)
            mode, second, third = meta.split()
            require(path in names and mode == "100644", "only regular non-executable Git files")
            require(third == "0" if layer == "index" else second == "blob", "unsupported Git state")
            oid = second if layer == "index" else third
            require(int(git(root, "cat-file", "-s", oid)) <= MIB, "Git object too large")
            data = git(root, "cat-file", "blob", oid)
            check_text(data)
            entries[layer + "/" + path] = data
            require(sum(map(len, entries.values())) <= MAX_BYTES, "archive too large")
    return entries


def populate_index(root, entries, layer):
    git(root, "read-tree", "--empty")
    for key, value in entries.items():
        part, name = key.split("/", 1)
        if part == layer:
            oid = git(root, "hash-object", "-w", "--stdin", data=value).strip().decode()
            git(root, "update-index", "--add", "--cacheinfo", "100644", oid, name)


def restore_git(root, entries):
    git(root, "init", "-q", "--template=", "-b", "handoff")
    populate_index(root, entries, "head")
    tree = git(root, "write-tree").strip().decode()
    ref = git(root, "commit-tree", tree, "-m", "Selected baseline").strip().decode()
    git(root, "update-ref", "HEAD", ref)
    populate_index(root, entries, "index")


def new_target(path):
    require(not os.path.lexists(path) and path.parent.is_dir() and not path.parent.is_symlink(),
            "choose a new destination with a trusted parent")


def publish_file(path, data):
    new_target(path)
    with tempfile.NamedTemporaryFile(dir=path.parent) as temp:
        temp.write(data)
        temp.flush()
        os.link(temp.name, path)


def publish_tree(path, entries, state):
    new_target(path)
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        root = Path(tmp)
        if state:
            restore_git(root, entries)
        for key, data in entries.items():
            layer, name = key.split("/", 1)
            if layer == "work":
                target = root / name
                target.parent.mkdir(parents=True, exist_ok=True)
                with target.open("xb") as stream:
                    stream.write(data)
        new_target(path)
        root.rename(path)


def pack(entries, state):
    manifest = {"format": 1, "git": state, "files": {k: digest(v) for k, v in entries.items()}}
    raw = io.BytesIO()
    with zipfile.ZipFile(raw, "w") as archive:
        archive.writestr(zipfile.ZipInfo("manifest.json"), json.dumps(manifest, sort_keys=True))
        for key in sorted(entries):
            archive.writestr(zipfile.ZipInfo(key), entries[key])
    return raw.getvalue()


def verify(raw, expected):
    """Accept only the canonical, stored ZIP produced here. Never extract a ZIP path."""
    require(len(raw) <= MAX_ARCHIVE and digest(raw) == expected, "package digest mismatch")
    entries = {}
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        members = archive.infolist()
        require(2 <= len(members) <= 769 and members[0].filename == "manifest.json")
        require(all(m.compress_type == zipfile.ZIP_STORED and not m.flag_bits
                    and m.file_size == m.compress_size <= MIB for m in members))
        require(sum(m.file_size for m in members[1:]) <= MAX_BYTES)
        manifest = json.loads(archive.read(members[0]))
        require(isinstance(manifest, dict) and type(manifest.get("git")) is bool)
        state = manifest["git"]
        for info in members[1:]:
            key = info.filename
            layer, name = key.split("/", 1)
            require(layer == "work" or (state and layer in {"index", "head"}))
            require(key not in entries and safe(name))
            data = archive.read(info)
            check_text(data)
            entries[key] = data
    check_names({k.split("/", 1)[1] for k in entries})
    require(raw == pack(entries, state), "invalid manifest or noncanonical archive")
    return entries, state


def export(args):
    require(not args.destination.resolve().is_relative_to(args.source.resolve()),
            "export outside the selected project")
    require(not args.compare_git or (args.plain and not args.harness),
            "compare Git in a selected plain export")
    names = args.file
    if args.harness:
        require(not names and not args.git_state, "choose harness or selected files")
        files = harness.verify(harness.root(args.source))
        names = ["harness.json", *sorted({"payload/" + digest(v) + ".txt" for v in files.values()})]
    check_names(names, project_sync.UPLOAD_FILES if args.plain else 256)
    require(not (args.git_state and args.plain), "Git layers need a local archive")
    entries = git_layers(args.source, names) if args.git_state else {}
    size = sum(map(len, entries.values()))
    limit = project_sync.UPLOAD_BYTES if args.plain else MAX_BYTES
    for name in names:
        try:
            data = read(args.source, name)
        except FileNotFoundError:
            require("index/" + name in entries or "head/" + name in entries, "missing selected file")
            continue
        check_text(data)
        entries["work/" + name] = data
        size += len(data)
        require(size <= limit, "selection exceeds size limit")
    if args.harness:
        require(json.loads(entries["work/harness.json"]) == json.loads(harness.manifest(files))
                and all(entries["work/payload/" + digest(v) + ".txt"] == v for v in files.values()),
                "staged harness changed")
    report = {"files": sorted(names), "bytes": size}
    if args.plain:
        selected = {name: entries["work/" + name] for name in names}
        report["sha256"] = digest(project_sync.encode(selected, upload=True))
        report["hashes"] = {name: digest(data) for name, data in selected.items()}
        if args.compare_git:
            layers = git_layers(args.source, names)
            layers.update(entries)
            report["git_hashes"] = {
                name: {layer: digest(layers[key]) if key in layers else None
                       for layer in ("head", "index", "work") for key in [layer + "/" + name]}
                for name in names}
        if not args.harness:
            report["skipped"] = plan(args.source)["skipped"]
        publish_tree(args.destination, entries, False)
    else:
        raw = pack(entries, args.git_state)
        publish_file(args.destination, raw)
        report["sha256"] = digest(raw)
    return report


def workspace_material(root):
    """Prepare an inert harness independently of the ordinary project selection."""
    files, info = harness.discover(harness.root(root), [], with_references=True)
    require(not info["errors"], "check skills, linked resources and configuration with the harness scan")
    if not files:
        return {}, None
    stage = {"harness.json": harness.manifest(files)}
    stage.update({"payload/" + digest(data) + ".txt": data for data in files.values()})
    for data in stage.values():
        check_text(data)
    return stage, {"sha256": digest(project_sync.encode(stage, upload=True)),
                   "files": info["files"], "integrations": info["integrations"]}


def workspace_excluded(name):
    # Keep assistant files out of the project even if the harness did not select them.
    parts = name.lower().split("/")
    return (parts[0] in {"skills", "emocio-review"}
            or parts[-1] in {"agents.md", "claude.md", "memory.md", "mcp.json",
                             "claude_desktop_config.json", "skill.md"}
            or parts[-1].endswith((".log", ".jsonl"))
            or any(p in harness.IGNORED for p in parts))


def review_workspace(dest, report):
    def show(text):
        print(text, file=sys.stderr)

    show("Review the files below. The original project will stay on your Mac.")
    for name in report["files"]:
        show("  " + name)
    show(f"Project · {len(report['files'])} files · {report['bytes']} bytes")
    show("SHA-256 " + report["sha256"])
    show("Omitted files or folders by reason " + json.dumps(report["skipped"], sort_keys=True))
    if assistant := report["assistant"]:
        show("Assistant instructions, skills and disabled connections")
        for name in assistant["files"]:
            show("  " + ascii(name))
        for row in assistant["integrations"]:
            show(f"  {row['id']} · disabled · {row['status']}")
        show("SHA-256 " + assistant["sha256"])
    show("Check for private text and unsafe instructions. No scanner can detect every secret.")
    show("Type yes to create a private, unencrypted copy at " + ascii(str(dest)) + " or press Return to cancel.")
    return sys.stdin.readline().strip() == "yes"


def migrate(args):
    """Review a directory selection and stage exactly the bytes bound to that review."""
    root, dest = args.source, args.destination
    new_target(dest)
    require(not dest.resolve().is_relative_to(root.resolve()), "stage outside the selected project")
    workspace = args.cmd == "workspace"
    if workspace:
        require(root.resolve() not in (Path.home().resolve(), Path("/")),
                "select one project, not a home or system folder")
    options = {"."} if workspace else set(args.include)
    require(all(n == "." or safe(n) for n in options), "unsafe selection")
    inventory = plan(root)
    if workspace:
        excluded = [name for name in inventory["files"] if workspace_excluded(name)]
        for name in excluded:
            del inventory["files"][name]
        if excluded:
            inventory["skipped"]["assistant or private path"] = len(excluded)
    paths = set()
    for item in options:
        matches = {path for path in inventory["files"]
                   if item == "." or path == item or path.startswith(item + "/")}
        require(matches, "selection has no eligible files")
        paths.update(matches)
    check_names(paths, project_sync.UPLOAD_FILES)

    selected = {}
    size = 0
    for name in sorted(paths):
        data = read(root, name, project_sync.UPLOAD_FILE_BYTES)
        check_text(data)
        size += len(data)
        require(size <= project_sync.UPLOAD_BYTES, "select a smaller tree, 8 MiB total")
        selected[name] = data
    try:
        wire = project_sync.encode(selected, upload=True)
    except ValueError:
        raise Refused("selection refused by Android transfer policy") from None
    report = {"files": {k: digest(v) for k, v in selected.items()},
              "bytes": size, "sha256": digest(wire), "skipped": inventory["skipped"],
              "reinstall": inventory["reinstall"], "environment": inventory["environment"],
              "authorization": inventory["authorization"]}
    if workspace:
        stage, report["assistant"] = workspace_material(root)
    binding = [str(root.resolve()), str(dest.resolve()), sorted(options), report]
    report["approval"] = digest(json.dumps(binding, sort_keys=True).encode())
    if workspace and args.review and review_workspace(dest, report):
        # Re-read everything after user review. A changed selection invalidates consent.
        args.review, args.approve = False, report["approval"]
        return migrate(args)
    report["staged"] = args.approve is not None
    if args.approve is not None:
        require(args.approve == report["approval"], "review expired, preview again")
        if workspace:
            selected = {"project/" + name: data for name, data in selected.items()}
            selected.update({"assistant/" + name: data for name, data in stage.items()})
            selected["workspace.json"] = harness.encoded({
                "version": 1, "project": report["sha256"],
                "assistant": report["assistant"]["sha256"] if stage else None})
        publish_tree(dest, {"work/" + name: data for name, data in selected.items()}, False)
    return report


def snapshot_files(snapshot, pin):
    raw = read(snapshot.parent, snapshot.name, 393216)
    require(digest(raw) == pin, "snapshot digest mismatch")
    rows = json.loads(raw)
    require(isinstance(rows, list) and 1 <= len(rows) <= 64)
    remote = {}
    for entry in rows:
        require(isinstance(entry, list) and len(entry) == 2)
        name, encoded = entry
        require(isinstance(name, str) and (encoded is None or isinstance(encoded, str)))
        remote[name] = None if encoded is None else base64.b64decode(encoded, validate=True)
    check_names(list(remote))
    require(raw == project_sync.encode(remote), "invalid snapshot")

    return remote


def restore(args):
    files = snapshot_files(args.source, args.sha256)
    require(None not in files.values(), "a restore cannot include deletions")
    for data in files.values():
        check_text(data)
    publish_tree(args.destination, {"work/" + k: v for k, v in files.items()}, False)
    return {"sha256": args.sha256, "files": sorted(files)}


def device_stage(remote, merged):
    """Pin every guest file to its reviewed snapshot, including unchanged paths."""
    rows, files = {}, {}
    for name, data in sorted(remote.items()):
        before = digest(data) if data is not None else None
        after = digest(merged[name]) if name in merged else None
        rows[name] = [before, after]
        if after is not None:
            files["payload/" + after + ".txt"] = merged[name]
    files["sync.json"] = harness.encoded({"version": 1, "files": rows})
    return files


def sync(args):
    """A reviewed, fresh copy of the shared selection. Both source trees stay intact."""
    for source in (args.base, args.source):
        require(source.is_dir() and not source.is_symlink(), "choose two stable project directories")
        require(not args.destination.resolve().is_relative_to(source.resolve()), "use a separate destination")
    remote = snapshot_files(args.snapshot, args.sha256)
    if args.device is not None:
        for path in (args.source, args.base, args.destination):
            harness.separate(args.device.resolve(), path.resolve())
        new_target(args.device)

    # Every missing file needs an explicit tombstone. A truncated selection cannot delete files.
    baseline = {}
    for path in args.base.rglob("*"):
        require(not path.is_symlink(), "unsafe baseline")
        if not path.is_dir():
            name = str(path.relative_to(args.base))
            require(name in remote, "snapshot omits approved paths")
            baseline[name] = read(args.base, name, 262144)
    require(baseline.keys() == remote.keys(), "paths differ from the approved selection")
    result = {"base_sha256": digest(project_sync.encode(baseline)), "snapshot_sha256": args.sha256,
              "conflicts": [], "deleted": [], "from_mac": [], "from_android": [], "hashes": {}}
    merged = {}
    for name, phone in sorted(remote.items()):
        original = baseline[name]
        try:
            mac = read(args.source, name, 262144)
        except FileNotFoundError:
            mac = None
        for data in (original, phone, mac):
            if data is not None:
                check_text(data)
        result["hashes"][name] = {key: digest(data) if data is not None else None
                                  for key, data in (("base", original), ("mac", mac), ("android", phone))}
        if mac == phone:
            chosen = mac
        elif mac == original:
            result["from_android"].append(name)
            chosen = phone
        elif phone == original:
            result["from_mac"].append(name)
            chosen = mac
        else:
            result["conflicts"].append(name)
            continue
        if chosen is None:
            result["deleted"].append(name)
        else:
            merged[name] = chosen
    if not result["conflicts"] and merged:
        result["sha256"] = digest(project_sync.encode(merged))
    if not result["conflicts"]:
        paths = [str(path.resolve()) for path in (args.source, args.base, args.destination)]
        if args.device is not None:
            paths.append(str(args.device.resolve()))
            stage = device_stage(remote, merged)
            result["device_sha256"] = digest(project_sync.encode(stage, upload=True))
        result["approval"] = digest(json.dumps([paths, result], sort_keys=True).encode())
    if args.approve is not None:
        require(not result["conflicts"], "conflicts remain, both versions preserved")
        require(args.approve == result["approval"], "review expired, compare files again")
        publish_tree(args.destination, {"work/" + k: v for k, v in merged.items()}, False)
        if args.device is not None:
            publish_tree(args.device, {"work/" + k: v for k, v in stage.items()}, False)
    return result


def transfer(raw, target, limit):
    """Simulate the receiver locally. Compare cached chunks before asking for missing ones."""
    new_target(target)
    require(limit is None or limit > 0, "invalid chunk limit")
    cache = target.parent / (".emocio-" + digest(raw))
    cache.mkdir(mode=0o700, exist_ok=True)
    info = cache.lstat()
    require(stat.S_ISDIR(info.st_mode) and info.st_uid == os.getuid()
            and not info.st_mode & 0o077, "unsafe cache")
    reused = copied = 0
    chunks = []
    for index, start in enumerate(range(0, len(raw), CHUNK)):
        expected = raw[start:start + CHUNK]
        path = cache / str(index)
        try:
            chunk = read(cache, path.name, CHUNK)
        except FileNotFoundError:
            chunk = None
        except Refused:
            info = path.lstat()
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "unsafe chunk")
            chunk = None
        if chunk == expected:
            reused += 1
        else:
            if copied == limit:
                return {"complete": False, "copied": copied, "reused": reused, "cache": str(cache)}
            with tempfile.NamedTemporaryFile(dir=cache, delete=False) as stream:
                stream.write(expected)
            os.replace(stream.name, path)
            chunk = read(cache, path.name, CHUNK)
            require(chunk == expected, "chunk mismatch")
            copied += 1
        chunks.append(chunk)
    data = b"".join(chunks)
    require(data == raw, "transfer mismatch")
    publish_file(target, data)
    for index in range(len(chunks)):
        (cache / str(index)).unlink(missing_ok=True)
    if not any(cache.iterdir()):
        cache.rmdir()
    return {"complete": True, "copied": copied, "reused": reused, "sha256": digest(data)}


SAMPLE = b"def total(price, quantity):\n    return price * quantity\n"
CHECK = b"from sample import total\nassert total(5, 3) == 15\n"


def demo(args):
    if args.action == "init":
        publish_tree(args.source, {"work/sample.py": SAMPLE, "work/check.py": CHECK}, False)
        return {"files": ["sample.py", "check.py"]}
    require(args.approve, "review the demo files and use --approve")
    # Copy only the reviewed bytes into a fresh installation. No project PYTHONPATH or scripts.
    source = read(args.source, "sample.py")
    test = read(args.source, "check.py")
    require(source == SAMPLE and test == CHECK, "review required, fixture changed")
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder)
        (path / "sample.py").write_bytes(source)
        (path / "check.py").write_bytes(test)
        for step, script in (("build", "import py_compile; py_compile.compile('sample.py', doraise=True)"),
                             ("test", "import sys; sys.path.insert(0, '.'); import check")):
            run = subprocess.run([sys.executable, "-I", "-S", "-c", script], cwd=folder,
                                 capture_output=True, env=ENV, timeout=10)
            require(not run.returncode, "demo " + step + " failed")
    return {"steps": ["install", "build", "test"]}


def vault_demo():
    """One disposable, synthetic-only CMS cycle. No way to provide project secrets."""
    openssl = next((p for p in ("/opt/homebrew/opt/openssl@3/bin/openssl",
                                "/usr/local/opt/openssl@3/bin/openssl", shutil.which("openssl"))
                    if p and os.access(p, os.X_OK)), None)
    require(openssl, "OpenSSL 3 with CMS AES-GCM unavailable")
    with tempfile.TemporaryDirectory() as folder:
        def run(*args, data=b"", negative=False):
            result = subprocess.run([openssl, *args], env=ENV, cwd=folder, input=data,
                                    capture_output=True, timeout=15)
            if negative:
                require(result.returncode != 0, "tamper check failed")
            else:
                require(result.returncode == 0, "OpenSSL 3 with CMS AES-GCM required")
            return result.stdout

        run("req", "-new", "-newkey", "rsa:2048", "-nodes", "-x509", "-days", "1",
            "-subj", "/CN=synthetic.invalid", "-keyout", "key.pem", "-out", "cert.pem")
        data = b"DEMO_VALUE=fixture-private-" + os.urandom(16).hex().encode()
        blob = Path(folder) / "vault.cms"
        blob.write_bytes(run("cms", "-encrypt", "-binary", "-outform", "DER",
                             "-aes-256-gcm", "cert.pem", data=data))
        encrypted = blob.read_bytes()
        require(data not in encrypted, "plaintext found")
        decrypt = ("cms", "-decrypt", "-binary", "-inform", "DER",
                   "-recip", "cert.pem", "-inkey", "key.pem")
        require(run(*decrypt, data=encrypted) == data, "restore failed")
        run(*decrypt, data=encrypted[:-1] + bytes([encrypted[-1] ^ 1]), negative=True)
    return {"encrypted": True, "restored": True, "deleted": not Path(folder).exists(),
            "tamper_rejected": True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="cmd", required=True)
    for cmd in ("scan", "plan", "migrate", "workspace", "sync", "restore", "export", "verify", "transfer", "import", "demo", "vault-demo"):
        p = sub.add_parser(cmd)
        if cmd == "demo":
            p.add_argument("action", choices=("init", "validate"))
            p.add_argument("--approve", action="store_true")
        if cmd != "vault-demo":
            p.add_argument("source", type=Path)
        if cmd in ("migrate", "workspace", "sync", "restore", "export", "transfer", "import"):
            p.add_argument("destination", type=Path)
        if cmd == "workspace":
            consent = p.add_mutually_exclusive_group()
            consent.add_argument("--review", action="store_true", help="review and confirm interactively")
            consent.add_argument("--approve", metavar="PREVIEW_DIGEST")
        if cmd == "migrate":
            p.add_argument("--include", action="append", required=True, metavar="FILE_OR_TREE",
                           help="select eligible working files recursively, use . for the project")
            p.add_argument("--approve", metavar="PREVIEW_DIGEST",
                           help="create a new reviewed upload folder only if the preview matches")
        if cmd == "sync":
            p.add_argument("--base", type=Path, required=True)
            p.add_argument("--snapshot", type=Path, required=True)
            p.add_argument("--device", type=Path, help="new folder for a guest-side reviewed sync")
            p.add_argument("--approve", metavar="PREVIEW_DIGEST")
        if cmd == "export":
            p.add_argument("--file", action="append", default=[])
            p.add_argument("--plain", action="store_true")
            p.add_argument("--git-state", action="store_true")
            p.add_argument("--compare-git", action="store_true")
            p.add_argument("--harness", action="store_true")
        if cmd in ("sync", "restore", "verify", "transfer", "import"):
            p.add_argument("--sha256", required=True)
        if cmd == "transfer":
            p.add_argument("--max-chunks", type=int)
    args = parser.parse_args()
    if args.cmd == "vault-demo":
        return vault_demo()
    if args.cmd == "demo":
        return demo(args)
    if args.cmd == "scan":
        return scan(args.source)
    if args.cmd == "plan":
        return plan(args.source)
    if args.cmd in ("migrate", "workspace"):
        return migrate(args)
    if args.cmd == "restore":
        return restore(args)
    if args.cmd == "sync":
        return sync(args)
    if args.cmd == "export":
        return export(args)
    raw = read(args.source.parent, args.source.name, MAX_ARCHIVE)
    entries, state = verify(raw, args.sha256)
    if args.cmd == "transfer":
        return transfer(raw, args.destination, args.max_chunks)
    if args.cmd == "import":
        publish_tree(args.destination, entries, state)
    return {"sha256": digest(raw), "git": state, "files": sorted({k.split("/", 1)[1] for k in entries})}


if __name__ == "__main__":
    os.umask(0o077)
    try:
        print(json.dumps(main(), sort_keys=True))
    except Refused as error:
        sys.exit(str(error))
    except (OSError, ValueError, RuntimeError, TypeError, KeyError, zipfile.BadZipFile,
            subprocess.SubprocessError):
        sys.exit("unavailable source, invalid input or operation failed")
