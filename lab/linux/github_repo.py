"""Read GitHub through the guest relay. Never check out or run project files."""
import base64
from contextlib import suppress
from http.client import HTTPSConnection, HTTPException
import json
import os
from pathlib import Path
import re
import shutil
import signal
import ssl
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlencode

PROJECTS = Path("/workspace/projects")
MIB = 1024 * 1024
MAX_FILE = 64 * 1024
MAX_TEXT = 8 * MIB
MAX_ENTRIES = 2000
OWNER = r"[a-zA-Z0-9][a-zA-Z0-9-]{0,38}"
NAME = re.compile(OWNER + r"/(?!\.{1,2}$)[a-zA-Z0-9._-]{1,100}")
SECRET = re.compile(rb"github_pat_|gh[pousr]_[a-zA-Z0-9]{20,}|sk-[A-Za-z0-9_-]{24,}|"
                    rb"-----BEGIN [A-Z ]*PRIVATE KEY-----|AKIA[A-Z0-9]{16}")
SENSITIVE = re.compile(r"(^|[._-])(credentials?|secrets?|passwords?|tokens?|id_(rsa|dsa|ecdsa|ed25519)|"
                       r"google-services|service[-_]?account|api[-_]?keys?)([._-]|$)|"
                       r"\.(pem|key|pfx|p12|p8|keystore|jks|kdbx|der)$", re.I)
ASSIGNMENT = re.compile(rb"""(api[-_]?key|access[-_]?token|password|secret)["']?\s*[:=]"""
                        rb"""\s*["']?[a-z0-9/+_.=-]{8,}""", re.I)


class GitHubError(ValueError):
    """Only fixed, public failure codes can cross the guest boundary."""
    def __init__(self, code):
        self.code = code
        super().__init__(code)


def _check(proxy, token):
    port = re.fullmatch(r"http://127\.0\.0\.1:([0-9]{1,5})", proxy)
    if not port or not 0 < int(port[1]) < 65536:
        raise GitHubError("INVALID")
    if token and not re.fullmatch(r"github_pat_[a-zA-Z0-9_]{20,240}", token):
        raise GitHubError("ACCESS")
    return int(port[1])


def _api(proxy, path, token):
    headers = {"User-Agent": "Emocio", "Accept": "application/vnd.github+json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    conn = HTTPSConnection("127.0.0.1", _check(proxy, token), timeout=15,
                           context=ssl.create_default_context())
    try:
        conn.set_tunnel("api.github.com", 443)
        conn.request("GET", path, headers=headers)
        response = conn.getresponse()
        if response.status == 429 or (response.status == 403 and (
                response.getheader("X-RateLimit-Remaining") == "0" or response.getheader("Retry-After"))):
            raise GitHubError("RATE_LIMIT")
        if response.status in (401, 403, 404):
            raise GitHubError("ACCESS")
        if response.status != 200:  # Includes every redirect.
            raise GitHubError("NETWORK")
        data = response.read(MIB + 1)
        if len(data) > MIB:
            raise GitHubError("LIMIT")
        return json.loads(data)
    except (OSError, HTTPException, json.JSONDecodeError, UnicodeError, RecursionError):
        raise GitHubError("NETWORK") from None
    finally:
        conn.close()


def _row(meta):
    if (not isinstance(meta, dict) or not isinstance(meta.get("full_name"), str)
            or not NAME.fullmatch(meta["full_name"]) or SECRET.search(meta["full_name"].encode())
            or type(meta.get("private")) is not bool
            or type(meta.get("size")) is not int or meta["size"] < 0):
        raise GitHubError("INVALID")
    return {"name": meta["full_name"], "size": meta["size"], "private": meta["private"]}


def catalog(proxy, query, token, page):
    _check(proxy, token)
    if type(page) is not int or not 1 <= page <= 100 or len(query) > 256 or SECRET.search(query.encode()):
        raise GitHubError("INVALID")
    query = query.strip()
    if not query and not token:
        query = "octocat/Hello-World"
    if "/" in query:
        if not NAME.fullmatch(query):
            raise GitHubError("INVALID")
        return [_row(_api(proxy, "/repos/" + query, token))] if page == 1 else []
    params = {"per_page": 10, "page": page}
    if not query:
        path = "/user/repos?" + urlencode({**params, "sort": "updated"})
    elif query.startswith("@"):
        if not re.fullmatch(OWNER, query[1:]):
            raise GitHubError("INVALID")
        path = "/users/" + query[1:] + "/repos?" + urlencode(params)
    else:
        path = "/search/repositories?" + urlencode({"q": query, **params})
    data = _api(proxy, path, token)
    if isinstance(data, dict):
        data = data.get("items")
    if not isinstance(data, list) or len(data) > 10:
        raise GitHubError("INVALID")
    return [_row(item) for item in data]


def _cancelled(cancel):
    if cancel is not None and cancel.is_set():
        raise GitHubError("CANCELLED")


# Run limits in a fresh interpreter, avoiding unsafe preexec_fn in this threaded guest.
_LIMITS = """
import os, resource, sys
resource.setrlimit(resource.RLIMIT_FSIZE, (24 << 20, 24 << 20))
resource.setrlimit(resource.RLIMIT_AS, (256 << 20, 256 << 20))
os.execvp('git', sys.argv[1:])
"""


def _git(root, *args, data=b"", index=None, proxy=None, token="", cancel=None):
    env = {"PATH": "/usr/bin:/bin", "HOME": "/dev/null", "GIT_TERMINAL_PROMPT": "0",
           "GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": "/dev/null",
           "GIT_ALLOW_PROTOCOL": "https" if proxy else "", "GIT_NO_REPLACE_OBJECTS": "1"}
    command = ["git", "-c", "core.hooksPath=/dev/null", "-c", "user.name=Emocio",
               "-c", "user.email=lab@example.invalid", "-c", "commit.gpgSign=false"]
    if index:
        env["GIT_INDEX_FILE"] = str(index)
    if proxy:
        command += ["-c", "http.proxy=" + proxy, "-c", "http.followRedirects=false",
                    "-c", "credential.helper=", "-c", "fetch.fsckObjects=true",
                    "-c", "fetch.unpackLimit=1", "-c", "pack.threads=1"]
        if token:
            basic = base64.b64encode(("x-access-token:" + token).encode()).decode()
            env.update(GIT_CONFIG_COUNT="1", GIT_CONFIG_KEY_0="http.https://github.com/.extraHeader",
                       GIT_CONFIG_VALUE_0="Authorization: Basic " + basic)
    if sys.platform == "linux":
        command = [sys.executable, "-I", "-B", "-S", "-c", _LIMITS] + command
    _cancelled(cancel)
    deadline = time.monotonic() + (100 if proxy else 30)
    # A hostile tree may expand far beyond its pack size. Bound stdout on disk
    # before ever bringing it into the session process.
    with tempfile.TemporaryFile() as source, tempfile.TemporaryFile() as out:
        source.write(data)
        source.seek(0)
        with subprocess.Popen([*command, *args], cwd=root, env=env, start_new_session=True,
                              stdin=source, stdout=out, stderr=subprocess.DEVNULL) as proc:
            try:
                while proc.poll() is None:
                    _cancelled(cancel)
                    if time.monotonic() > deadline:
                        raise GitHubError("NETWORK" if proxy else "GIT")
                    with suppress(subprocess.TimeoutExpired):
                        proc.wait(timeout=0.25)
            finally:
                if proc.poll() is None:
                    with suppress(ProcessLookupError):
                        os.killpg(proc.pid, signal.SIGKILL)
        if proc.returncode:
            raise GitHubError("ACCESS" if token else "GIT")
        if out.tell() > MAX_TEXT + MIB:
            raise GitHubError("LIMIT")
        out.seek(0)
        return out.read()


STAGE_PREFIX = ".emocio-stage-"


def _recover_stages(parent):
    # The guest serializes imports and commits. Only disposable staging folders
    # use this prefix. Never follow a link or remove a published repository.
    for child in parent.glob(STAGE_PREFIX + "*"):
        if not child.is_symlink() and child.is_dir():
            shutil.rmtree(child)


def checkout(proxy, name, token, progress, cancel):
    _check(proxy, token)
    _cancelled(cancel)
    if not NAME.fullmatch(name) or SECRET.search(name.encode()):
        raise GitHubError("INVALID")
    progress("Checking repository access")
    meta = _api(proxy, "/repos/" + name, token)
    row = _row(meta)
    identity = meta.get("id")
    if row["name"].lower() != name.lower() or type(identity) is not int or identity <= 0:
        raise GitHubError("INVALID")
    private = row["private"]
    if private and not token:
        raise GitHubError("ACCESS")
    _cancelled(cancel)
    PROJECTS.mkdir(mode=0o700, exist_ok=True)
    root = PROJECTS / (str(identity) + ("-private" if private else "-public"))
    if PROJECTS.is_symlink() or root.is_symlink():
        raise GitHubError("INVALID")
    _recover_stages(PROJECTS)
    name = row["name"]
    url = "https://github.com/" + name + ".git"
    connection = dict(proxy=proxy, token=token if private else "", cancel=cancel)
    if root.exists():
        if private:
            # Metadata permission alone does not grant access to the Git contents.
            _git(root, "ls-remote", "--exit-code", url, "HEAD", **connection)
        _recover_stages(root)
        progress("Opening local repository")
        # The session serializes all requests and exclusively owns the volume.
        # These can only be stale locks left by a killed update-ref.
        for lock in ("HEAD.lock", "refs/heads/local.lock"):
            (root / lock).unlink(missing_ok=True)
        return Repository(root, name, cancel)
    if row["size"] > 16384 or shutil.disk_usage(PROJECTS).free < 32 * MIB:
        raise GitHubError("LIMIT")
    progress("Downloading latest commit")
    with tempfile.TemporaryDirectory(dir=PROJECTS, prefix=STAGE_PREFIX) as stage:
        repo = Path(stage) / "repo"
        repo.mkdir(mode=0o700)
        _git(repo, "init", "--bare", "--template=", "-q", "-b", "local", ".", cancel=cancel)
        # A depth-one fetch into a bare repository leaves no remote URL, checkout,
        # submodule, or fetched hook. Only the fixed local branch is updated.
        _git(repo, "fetch", "-q", "--depth=1", "--no-tags", "--no-recurse-submodules",
             "--no-write-fetch-head", "--no-auto-maintenance", url, "HEAD:refs/heads/local",
             **connection)
        progress("Checking project files")
        result = Repository(repo, name, cancel)
        _cancelled(cancel)
        repo.rename(root)
        result._root = root
        return result


def _safe_path(path):
    return (isinstance(path, str) and 0 < len(path) <= 240
            and all(re.fullmatch(r"[\w+@()-][\w+@(). -]{0,119}", part)
                    and not part.endswith((" ", ".")) and not SENSITIVE.search(part)
                    for part in path.split("/")) and not SECRET.search(path.encode()))


def _text(data):
    if len(data) > MAX_FILE or SECRET.search(data) or ASSIGNMENT.search(data):
        return None
    try:
        text = data.decode("utf-8")
    except UnicodeError:
        return None
    # Do not pass formatting controls that can disguise changes in the diff.
    if re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]", text):
        return None
    return text


class Repository:
    """A bounded snapshot of readable blobs. Publish only by compare-and-swap of HEAD."""
    def __init__(self, root, name, cancel):
        self._root = root
        self.name = name
        self.head = _git(root, "rev-parse", "--verify", "HEAD^{commit}", cancel=cancel).decode().strip()
        self._all = set()
        self._files = {}
        tree = _git(root, "ls-tree", "-rlz", self.head, cancel=cancel)
        if tree.count(b"\0") > MAX_ENTRIES:
            raise GitHubError("LIMIT")
        total = 0
        blobs = []
        for entry in tree.rstrip(b"\0").split(b"\0"):
            if not entry:
                continue
            header, raw = entry.split(b"\t", 1)
            mode, _, oid, size = header.split()
            path = os.fsdecode(raw)
            self._all.add(path)
            if mode in (b"100644", b"100755") and _safe_path(path) and int(size) <= MAX_FILE:
                total += int(size)
                if total > MAX_TEXT:
                    raise GitHubError("LIMIT")
                blobs.append((path, mode, oid, int(size)))
        self._budget_used = total
        data = _git(root, "cat-file", "--batch", data=b"".join(b[2] + b"\n" for b in blobs),
                    cancel=cancel)
        pos = 0
        for path, mode, oid, size in blobs:
            header = oid + b" blob " + str(size).encode() + b"\n"
            if not data.startswith(header, pos):
                raise GitHubError("GIT")
            pos += len(header)
            content = _text(data[pos:pos + size])
            if content is not None:
                self._files[path] = (mode, content)
            pos += size + 1

    def files(self):
        return sorted(self._files)

    def read(self, path):
        if path not in self._files:
            raise GitHubError("INVALID")
        return self._files[path][1]

    def validate(self, changes):
        if not isinstance(changes, dict) or not 1 <= len(changes) <= 8:
            raise GitHubError("INVALID")
        paths = self._all.union(changes)
        if len(paths) > MAX_ENTRIES:
            raise GitHubError("LIMIT")
        total = self._budget_used
        for path, content in changes.items():
            if (not _safe_path(path) or not isinstance(content, str)
                    or _text(content.encode()) is None
                    or (path in self._all and path not in self._files)
                    or any(p.startswith(path + "/") or path.startswith(p + "/") for p in paths)):
                raise GitHubError("INVALID")
            previous = self._files.get(path, (None, ""))[1]
            total += len(content.encode()) - len(previous.encode())
        if total > MAX_TEXT:
            raise GitHubError("LIMIT")
        return total

    def apply(self, changes):
        total = self.validate(changes)
        if shutil.disk_usage(self._root).free < 4 * MIB:
            raise GitHubError("LIMIT")
        updated = {}
        with tempfile.TemporaryDirectory(dir=self._root, prefix=STAGE_PREFIX) as stage:
            index = Path(stage) / "index"
            _git(self._root, "read-tree", self.head, index=index)
            records = []
            for path, content in changes.items():
                mode = self._files.get(path, (b"100644", ""))[0]
                oid = _git(self._root, "hash-object", "-w", "--stdin", data=content.encode()).strip()
                records.append(mode + b" " + oid + b"\t" + path.encode() + b"\0")
                updated[path] = (mode, content)
            _git(self._root, "update-index", "-z", "--index-info", index=index, data=b"".join(records))
            tree = _git(self._root, "write-tree", index=index).decode().strip()
            new = _git(self._root, "commit-tree", tree, "-p", self.head,
                       "-m", "Apply reviewed Codex changes").decode().strip()
        _git(self._root, "update-ref", "HEAD", new, self.head)
        self._budget_used = total
        self._files.update(updated)
        self._all.update(changes)
        self.head = new
        return new
