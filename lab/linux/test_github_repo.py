"""Offline GitHub transport tests and real bare Git transactions."""
import base64
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from threading import Event
import unittest
from unittest.mock import patch

import github_repo as gh

PROXY = "http://127.0.0.1:2345"
TOKEN = "github_pat_" + "a" * 80
META = {"id": 123, "full_name": "octocat/Hello-World", "size": 12, "private": False}
ROW = {"name": META["full_name"], "size": 12, "private": False}


class CatalogTests(unittest.TestCase):
    def setUp(self):
        self.connection = self.enterContext(patch.object(gh, "HTTPSConnection"))
        self.conn = self.connection.return_value
        self.response = self.conn.getresponse.return_value
        self.response.status = 200

    def test_public_default_lookup_and_pagination(self):
        self.response.read.return_value = json.dumps(META).encode()
        self.assertEqual(gh.catalog(PROXY, "", "", 1), [ROW])
        self.conn.set_tunnel.assert_called_once_with("api.github.com", 443)
        method, path = self.conn.request.call_args.args
        self.assertEqual((method, path), ("GET", "/repos/octocat/Hello-World"))
        self.assertNotIn("Authorization", self.conn.request.call_args.kwargs["headers"])
        self.assertEqual(gh.catalog(PROXY, META["full_name"], "", 2), [])
        self.response.read.return_value = json.dumps([META]).encode()
        self.assertEqual(gh.catalog(PROXY, "@octocat", "", 2), [ROW])
        self.assertIn("/users/octocat/repos?", self.conn.request.call_args.args[1])
        self.assertIn("page=2", self.conn.request.call_args.args[1])
        self.response.read.return_value = json.dumps({"items": [META]}).encode()
        self.assertEqual(gh.catalog(PROXY, "hello world", "", 1), [ROW])
        self.assertIn("/search/repositories?q=hello+world", self.conn.request.call_args.args[1])

    def test_account_list_and_private_lookup(self):
        private = dict(META, private=True)
        self.response.read.return_value = json.dumps([private]).encode()
        self.assertEqual(gh.catalog(PROXY, "", TOKEN, 1), [dict(ROW, private=True)])
        path = self.conn.request.call_args.args[1]
        self.assertIn("/user/repos?", path)
        self.assertIn("per_page=10", path)
        self.assertNotIn(TOKEN, path)
        self.assertEqual(self.conn.request.call_args.kwargs["headers"]["Authorization"],
                         "Bearer " + TOKEN)
        self.response.read.return_value = json.dumps(private).encode()
        self.assertEqual(gh.catalog(PROXY, "octocat/hello-world", TOKEN, 1), [dict(ROW, private=True)])

    def test_reject_invalid_hosts_paths_tokens_and_pages_before_network(self):
        for args in (("http://github.com:123", "", "", 1), (PROXY, "../repo", "", 1),
                     (PROXY, "x/..", "", 1), (PROXY, "owner/repo?x", "", 1),
                     (PROXY, "https://git.example/x", "", 1), (PROXY, "x/y", "", 0),
                     (PROXY, "", "ghp_classic", 1), (PROXY, "", TOKEN + "\n", 1),
                     (PROXY, TOKEN, "", 1)):
            with self.assertRaises(gh.GitHubError):
                gh.catalog(*args)
        self.connection.assert_not_called()

    def test_no_redirects_and_sanitized_failure_codes(self):
        for status, code in ((301, "NETWORK"), (404, "ACCESS"), (429, "RATE_LIMIT"),
                             (401, "ACCESS"), (500, "NETWORK")):
            self.response.status = status
            with self.assertRaises(gh.GitHubError) as err:
                gh.catalog(PROXY, "", TOKEN, 1)
            self.assertEqual(err.exception.code, code)
            self.assertNotIn(TOKEN, str(err.exception))
        self.assertEqual(self.conn.request.call_count, 5)
        self.assertEqual(self.conn.close.call_count, 5)

    def test_oversized_invalid_and_rate_limited_responses(self):
        self.response.read.return_value = b" " * (1024 * 1024 + 1)
        with self.assertRaisesRegex(gh.GitHubError, "LIMIT"):
            gh.catalog(PROXY, "", "", 1)
        self.response.read.return_value = json.dumps(dict(META, full_name="../x")).encode()
        with self.assertRaisesRegex(gh.GitHubError, "INVALID"):
            gh.catalog(PROXY, "", "", 1)
        self.response.status = 403
        self.response.getheader.return_value = "0"
        with self.assertRaisesRegex(gh.GitHubError, "RATE_LIMIT"):
            gh.catalog(PROXY, "", TOKEN, 1)


class CheckoutTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.projects = self.root / "projects"
        self.enterContext(patch.object(gh, "PROJECTS", self.projects))
        self.meta = self.enterContext(patch.object(gh, "_api", return_value=META))
        self.cancel = Event()
        self.steps = []
        self.source = self.root / "source"
        self.source.mkdir()
        self.git("init", "-q", "-b", "main")
        (self.source / "README").write_bytes("hello ქართული\r\n".encode())
        (self.source / "run.sh").write_text("#!/bin/sh\nexit 1\n")
        (self.source / "run.sh").chmod(0o755)
        (self.source / ".env").write_text("hidden")
        (self.source / "private.key").write_text("hidden")
        (self.source / "config.yml").write_text('api_key: "untrusted-access-credential"')
        (self.source / "google-services.json").write_text("{}")
        (self.source / "id_ecdsa").write_text("hidden")
        (self.source / "binary.txt").write_bytes(b"hello\0")
        (self.source / "invalid.txt").write_bytes(b"\xff")
        (self.source / "bidi.txt").write_text("abc\u202edef")
        (self.source / "large.txt").write_bytes(b"x" * 65537)
        (self.source / "link").symlink_to("/etc/passwd")
        self.git("add", ".")
        self.git("update-index", "--add", "--cacheinfo", "160000," + "1" * 40 + ",nested")
        self.git("commit", "-qm", "fixture")

        # Exercise the real Git transport and object store, substituting only the HTTPS peer.
        popen = subprocess.Popen
        self.fetches = []
        self.auth = []

        def local_git(args, **kwargs):
            url = "https://github.com/octocat/Hello-World.git"
            self.assertNotIn(TOKEN, str(args))
            self.assertNotIn("Authorization:", str(args))
            self.assertNotIn(TOKEN, str(kwargs["env"]))
            if url in args:
                self.fetches.append(args)
                self.auth.append(kwargs["env"].get("GIT_CONFIG_VALUE_0"))
                self.assertIn("http.followRedirects=false", args)
                self.assertIn("http.proxy=" + PROXY, args)
                self.assertEqual(kwargs["env"]["GIT_ALLOW_PROTOCOL"], "https")
                kwargs["env"]["GIT_ALLOW_PROTOCOL"] = "file"
                args = [self.source.as_uri() if part == url else part for part in args]
            else:
                self.assertNotIn("GIT_CONFIG_VALUE_0", kwargs.get("env", {}))
                self.assertFalse(any(s.startswith("https://") for s in args))
            return popen(args, **kwargs)

        self.enterContext(patch.object(gh.subprocess, "Popen", side_effect=local_git))

    def git(self, *args):
        return subprocess.check_output([shutil.which("git"), "-c", "user.name=Test", "-c",
                                        "user.email=test@example.invalid", "-c",
                                        "core.hooksPath=/dev/null", "-c", "commit.gpgSign=false",
                                        *args], cwd=self.source,
                                       env={"PATH": "/usr/bin:/bin", "GIT_CONFIG_NOSYSTEM": "1",
                                            "GIT_CONFIG_GLOBAL": "/dev/null"})

    def open(self, token=""):
        return gh.checkout(PROXY, META["full_name"], token, self.steps.append, self.cancel)

    def test_abandoned_imports_are_reclaimed_without_losing_local_commits(self):
        head = self.open().apply({"README": "local"})
        for root in [self.projects, self.projects / "123-public"]:
            stage = root / ".emocio-stage-old"
            stage.mkdir()
            (stage / "partial").write_bytes(b"partial")
        self.assertEqual(self.open().head, head)
        self.assertFalse(list(self.projects.rglob(".emocio-stage-*")))

    def test_safe_selection_and_atomic_local_commit_survive_reopen(self):
        repo = self.open()
        self.assertEqual(repo.name, ROW["name"])
        self.assertEqual(repo.files(), ["README", "run.sh"])
        self.assertEqual(repo.read("README"), "hello ქართული\r\n")
        old = repo.head
        self.assertEqual(old, self.git("rev-parse", "HEAD").decode().strip())
        saved = repo.apply({"run.sh": "echo hi\n", "src/new.py": "x = 1\n"})
        self.assertNotEqual(saved, old)
        self.assertEqual(saved, repo.head)
        after = self.open()
        self.assertEqual(after.head, saved)
        self.assertEqual(after.read("src/new.py"), "x = 1\n")
        self.assertEqual(after.read("run.sh"), "echo hi\n")
        self.assertEqual(len(self.fetches), 1)
        self.assertEqual(self.auth, [None])
        self.assertEqual(self.git("rev-parse", "HEAD").decode().strip(), old)
        self.assertNotIn("push", str(self.fetches))
        bare = str(next(self.projects.iterdir()))
        self.assertEqual(self.git("--git-dir", bare, "remote"), b"")
        self.assertEqual(self.git("--git-dir", bare, "show", "HEAD:.env"), b"hidden")
        self.assertTrue(self.git("--git-dir", bare, "ls-tree", "HEAD", "run.sh").startswith(b"100755 "))

    def test_unsafe_inputs_cannot_overwrite_or_shadow_hidden_objects(self):
        repo = self.open()
        before = repo.head
        for path in ("link", "link/a", "nested", "nested/a", "run.sh/other", "private.key",
                     ".git/config", "x/../a", "../other", "a\\b", "a//b", "x/.env.test",
                     "/absolute", ".env", "binary.txt", "large.txt", "config.yml",
                     "google-services.json", "id_ecdsa", TOKEN + ".txt"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                repo.read(path)
            with self.subTest(path=path), self.assertRaises(ValueError):
                repo.apply({"README": "changed", path: "incorrect"})
        for changes in ({"a": "foo", "a/b": "bar"}, {"README": "\0"}, {"x": "\u202ehidden"},
                        {"README": "x" * 65537}, {"x": TOKEN}, {}):
            with self.assertRaises(ValueError):
                repo.validate(changes)
        self.assertEqual(self.open().head, before)

    def test_stale_transaction_cannot_override_a_newer_head(self):
        first = self.open()
        stale = self.open()
        new = first.apply({"README": "new"})
        with self.assertRaises(ValueError):
            stale.apply({"README": "old"})
        self.assertEqual(self.open().head, new)

    def test_private_reopen_rechecks_content_access_and_keeps_token_out_of_disk(self):
        self.meta.return_value = dict(META, private=True)
        with self.assertRaises(gh.GitHubError):
            self.open()
        head = self.open(TOKEN).head
        self.assertEqual(self.open(TOKEN).head, head)
        self.assertIn("ls-remote", self.fetches[-1])
        basic = base64.b64encode(("x-access-token:" + TOKEN).encode())
        self.assertEqual(self.auth, ["Authorization: Basic " + basic.decode()] * 2)
        with self.assertRaises(gh.GitHubError):
            self.open()
        for file in self.projects.rglob("*"):
            if file.is_file():
                self.assertNotIn(TOKEN.encode(), file.read_bytes())
                self.assertNotIn(basic, file.read_bytes())
        self.assertNotIn(TOKEN, str(self.steps))

    def test_private_metadata_is_insufficient_after_read_access_revoked(self):
        self.meta.return_value = dict(META, private=True)
        self.open(TOKEN)
        self.source.rename(self.root / "unavailable")
        with self.assertRaisesRegex(gh.GitHubError, "ACCESS"):
            self.open(TOKEN)

    def test_mismatched_metadata_or_symlinked_root_rejected(self):
        self.meta.return_value = dict(META, full_name="different/repo")
        with self.assertRaisesRegex(gh.GitHubError, "INVALID"):
            self.open()
        self.meta.return_value = META
        self.projects.symlink_to(self.source)
        with self.assertRaisesRegex(gh.GitHubError, "INVALID"):
            self.open()
        self.assertEqual(self.fetches, [])

    def test_cancellation_while_screening_discards_partial_snapshot(self):
        def progress(text):
            if text == "Checking project files":
                self.cancel.set()
        with self.assertRaisesRegex(gh.GitHubError, "CANCELLED"):
            gh.checkout(PROXY, META["full_name"], "", progress, self.cancel)
        self.assertEqual(list(self.projects.iterdir()), [])

    def test_bounds_and_cancellation_prevent_download(self):
        self.meta.return_value = dict(META, size=16385)
        with self.assertRaisesRegex(gh.GitHubError, "LIMIT"):
            self.open()
        self.cancel.set()
        with self.assertRaisesRegex(gh.GitHubError, "CANCELLED"):
            self.open()
        self.assertEqual(self.fetches, [])

    def test_interrupted_publication_reopens_and_allows_next_transaction(self):
        old = self.open().head
        repo = next(self.projects.iterdir())
        for lock in ("refs/heads/local.lock", "HEAD.lock"):
            (repo / lock).write_text("interrupted")
        reopened = self.open()
        self.assertEqual(reopened.head, old)
        self.assertNotEqual(reopened.apply({"README": "ready"}), old)

    def test_import_rejected_before_publication_and_no_staging_files_left(self):
        with patch.object(gh, "MAX_ENTRIES", 1), self.assertRaisesRegex(gh.GitHubError, "LIMIT"):
            self.open()
        self.assertEqual(list(self.projects.iterdir()), [])

    def test_repository_identity_changes_do_not_restore_previous_local_edits(self):
        edited = self.open().apply({"README": "local"})
        self.meta.return_value = dict(META, id=456)
        reopened = self.open()
        self.assertNotEqual(edited, reopened.head)
        self.assertEqual(reopened.read("README"), "hello ქართული\r\n")

    def test_reopening_cannot_exceed_import_budget_after_edit(self):
        repo = self.open()
        visible = sum(len(repo.read(path).encode()) for path in repo.files())
        with patch.object(gh, "MAX_TEXT", visible + 4), self.assertRaisesRegex(gh.GitHubError, "LIMIT"):
            repo.validate({"new.txt": "1234"})
