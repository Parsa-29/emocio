"""One GitHub selection and one reviewed, local-only proposal per Linux session."""
import base64
from contextlib import contextmanager
import difflib
import io
import json
import threading

import github_repo
import live_task


ERRORS = {"ACCESS", "GIT", "INVALID", "LIMIT", "NETWORK", "RATE_LIMIT"}


def preview(repo, changes, cancel):
    """Keep a proposal only when the entire diff fits the phone's review pane."""
    if changes:
        repo.validate(changes)
    paths = set(repo.files())
    review = {}
    parts = []
    size = 0
    for path, text in sorted(changes.items()):
        check_cancel(cancel)
        old = repo.read(path) if path in paths else None
        if old == text:
            continue
        review[path] = text
        before = io.StringIO(old or "").readlines()
        after = io.StringIO(text).readlines()
        # Bound the work of SequenceMatcher even on adversarial repeated lines.
        if len(before) + len(after) > 4096:
            raise github_repo.GitHubError("LIMIT")
        source = "a/" + path if old is not None else "/dev/null"
        lines = difflib.unified_diff(before, after, source, "b/" + path)
        if old is None and not text:
            lines = ["--- /dev/null\n", "+++ b/" + path + "\n", "(empty file)\n"]
        for line in lines:
            if not line.endswith("\n"):
                line += "\n\\ No newline at end of file\n"
            size += len(line.encode())
            if size > 32 * 1024:
                raise github_repo.GitHubError("LIMIT")
            parts.append(line)
    return review, "".join(parts)


def check_cancel(cancel):
    if cancel.is_set():
        raise InterruptedError()


class Projects:
    def __init__(self, proxy, client, send):
        self.proxy, self.client, self.send = proxy, client, send
        self.token = ""
        self.names = set()
        self.repo = None
        self.pending = {}
        self.sequence = 0
        self.disk = threading.Lock()
        self.stopping = False

    def stop(self):
        # After session.py signals cancellation, wait for Git to release the volume.
        with self.disk:
            self.stopping = True
            self.token = ""

    @contextmanager
    def _use_disk(self, cancel):
        with self.disk:
            if self.stopping:
                raise InterruptedError()
            check_cancel(cancel)
            yield

    def execute(self, command, authenticated, cancel):
        sequence = 0

        def emit(kind, **fields):
            body = json.dumps({"id": sequence, "kind": kind, **fields},
                              ensure_ascii=False, separators=(",", ":")).encode()
            self.send("AC PROJECT " + base64.b64encode(body).decode())

        try:
            if not command.startswith("PROJECT ") or len(command) > 16384:
                raise ValueError()
            data = json.loads(base64.b64decode(command[8:], validate=True).decode())
            if type(data["id"]) is not int or not 0 < data["id"] < 2**63:
                raise ValueError()
            sequence = data["id"]
            if sequence <= self.sequence:
                raise ValueError()
            self.sequence = sequence
            check_cancel(cancel)
            if self.stopping:
                raise InterruptedError()
            self._dispatch(data, authenticated, cancel, emit)
        except InterruptedError:
            emit("cancelled")
        except github_repo.GitHubError as exc:
            if exc.code == "CANCELLED":
                emit("cancelled")
            else:
                emit("error", text=exc.code if exc.code in ERRORS else "INVALID")
        except Exception:
            # Remote exceptions may contain private URLs, auth or model output.
            emit("error", text="INVALID")

    def _dispatch(self, data, authenticated, cancel, emit):
        op = data["op"]
        if self.pending and op not in ("apply", "discard"):
            emit("error", text="PENDING")
        elif op == "list":
            query = data.get("query", "")
            page = data.get("page", 1)
            token = data.get("token", self.token)
            if (not isinstance(token, str) or not isinstance(query, str)
                    or len(query.encode()) > 512 or github_repo.SECRET.search(query.encode())
                    or any(ord(c) < 32 for c in query)):
                raise ValueError()
            repos = github_repo.catalog(self.proxy, query, token, page)
            check_cancel(cancel)
            self.names = {repo["name"] for repo in repos}
            self.token = token
            self.repo = None
            emit("list", repos=repos, query=query, page=page, connected=bool(token))
        elif op == "open" and data["name"] in self.names:
            with self._use_disk(cancel):
                repo = github_repo.checkout(self.proxy, data["name"], self.token,
                                            lambda text: emit("activity", text=text), cancel)
            check_cancel(cancel)
            self.repo = repo
            emit("opened", name=repo.name, head=repo.head, files=len(repo.files()))
        elif op == "run" and self.repo:
            if not authenticated:
                emit("error", text="AUTH")
                return
            self._run(data["prompt"], cancel, emit)
        elif op == "apply" and self.pending:
            with self._use_disk(cancel):
                head = self.repo.apply(self.pending)
                self.pending = {}
            emit("applied", head=head, files=len(self.repo.files()))
        elif op == "discard" and self.pending:
            self.pending = {}
            emit("discarded")
        elif op == "close":
            self.repo = None
            emit("closed")
        elif op == "forget":
            self.token = ""
            self.names.clear()
            self.repo = None
            emit("forgotten")
        else:
            raise ValueError()

    def _run(self, prompt, cancel, emit):
        if (not isinstance(prompt, str) or not prompt.strip() or "\0" in prompt
                or len(prompt.encode()) > 6000 or github_repo.SECRET.search(prompt.encode())):
            raise ValueError()

        def stream(kind, text):
            for pos in range(0, len(text), 480):
                check_cancel(cancel)
                emit(kind, text=text[pos:pos + 480])

        try:
            changes = live_task.perform(self.client, self.repo, prompt, stream, cancel)
        except InterruptedError:
            raise
        except Exception:
            check_cancel(cancel)
            emit("error", text="CODEX")
            return
        check_cancel(cancel)
        review, diff = preview(self.repo, changes, cancel)
        stream("diff", diff)
        check_cancel(cancel)
        self.pending = review
        emit("done", changes=len(review))
