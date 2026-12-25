"""Root-owned, single-fixture Git repository. The model never sees the disk."""
import base64
import os
from pathlib import Path
import subprocess
import tempfile


def container_check(candidate, expected="0 500"):
    # Only called for the fixed fixture or its byte-exact correction. The six-case verifier stays on the host.
    result = subprocess.run([
        "docker", "run", "-i", "--rm", "--pull", "never", "--network", "none",
        "--read-only", "--user", "65534:65534", "--cap-drop", "ALL",
        "--security-opt", "no-new-privileges",
        "emocio-python:local", "/usr/bin/python3.12", "-I", "-S", "-B", "-"
    ], input=candidate + "\nprint(shipping_fee(10000), shipping_fee(9999))\n",
        capture_output=True, text=True, timeout=100, check=True)
    if result.stdout.strip() != expected:
        raise ValueError("container check failed")


class Workspace:
    def __init__(self, repo=Path("/workspace/repo"), fixture=Path("/opt/fixture.py")):
        self.repo = repo
        self.original = fixture.read_bytes()
        self.fixed = self.original.replace(b"total > 10000", b"total >= 10000")
        if self.original == self.fixed or repo.is_symlink():
            raise ValueError("invalid fixture")
        self.file = repo / "shipping.py"
        if not repo.exists():
            with tempfile.TemporaryDirectory(dir=repo.parent) as stage:
                initial = Path(stage) / "repo"
                initial.mkdir(mode=0o700)
                self._git(initial, "init", "-q", "-b", "main")
                (initial / "shipping.py").write_bytes(self.original)
                self._commit(initial, "Start shipping exercise")
                initial.rename(repo)
        # QEMU holds the sole write lock on this private volume. No Git process
        # from a previous VM survives boot. Clear only interrupted transaction locks.
        for name in ("index.lock", "HEAD.lock", "refs/heads/main.lock"):
            (repo / ".git" / name).unlink(missing_ok=True)
        # Recover a crash after atomic file publication and before the Git commit.
        actual = self._read()
        if actual != self._git(repo, "show", "HEAD:shipping.py"):
            if actual != self.fixed:
                raise ValueError("conflicting workspace")
            self._commit(repo, "Recover verified shipping correction")

    @staticmethod
    def _git(repo, *args):
        return subprocess.run(["git", "-c", "user.name=Emocio", "-c",
                               "user.email=lab@example.invalid", "-c", "core.hooksPath=/dev/null",
                               "-c", "commit.gpgSign=false", *args], cwd=repo,
                              capture_output=True, check=True, timeout=30).stdout

    def _commit(self, repo, message):
        self._git(repo, "add", "--", "shipping.py")
        self._git(repo, "commit", "-qm", message)

    def _read(self):
        if self.file.is_symlink() or not self.file.is_file() or self.file.stat().st_size > 1024:
            raise ValueError("missing or invalid sample")
        data = self.file.read_bytes()
        if data not in (self.original, self.fixed):
            raise ValueError("unknown sample")
        return data

    def pending(self):
        if self._read() != self.original:
            raise ValueError("already solved")
        return self.original.decode()

    def apply(self, candidate):
        self.pending()
        if candidate.encode() != self.fixed:
            raise ValueError("unexpected candidate")
        container_check(candidate)
        self.pending()
        with tempfile.NamedTemporaryFile(dir=self.repo, delete=False) as tmp:
            tmp.write(candidate.encode())
            tmp.flush()
            os.fsync(tmp.fileno())
        os.replace(tmp.name, self.file)
        self._commit(self.repo, "Fix free shipping at 100 GEL with Codex")

    def evidence(self):
        digest = self._git(self.repo, "rev-parse", "--verify", "HEAD^{commit}").decode().strip()
        data = self._read()
        if self._git(self.repo, "show", digest + ":shipping.py") != data:
            raise ValueError("commit mismatch")
        return "AC WORK " + digest + " " + base64.b64encode(data).decode()
