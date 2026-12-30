"""Exercise the preparation step using small archives and no network."""
import hashlib
import io
import os
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import prepare


def archive(files):
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode="w:gz") as package:
        for name, content in files.items():
            member = tarfile.TarInfo(name)
            member.size = len(content)
            package.addfile(member, io.BytesIO(content))
    return data.getvalue()


class PrepareTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name)
        self.lock = self.work / "packages.lock"
        self.files = {
            "main/aarch64/shared.apk": archive({"lib/common": b"base"}),
            "community/aarch64/qemu.apk": archive({
                "usr/bin/qemu-system-aarch64": b"qemu", "usr/lib/q": b"lib",
                "usr/bin/extra": b"omit",
            }),
            "main/aarch64/guest.apk": archive({"lib/common": b"guest"}),
            "codex-0.180.0-linux-arm64.tgz": archive({
                prepare.CLI: b"cli",
                prepare.CLI.replace("bin/codex", "codex-package.json"):
                    b'{"layoutVersion":1,"entrypoint":"bin/codex","target":"aarch64-unknown-linux-musl","version":"0.180.0"}',
                prepare.CLI.replace("bin/codex", "codex-path/rg"): b"rg",
                prepare.CLI.replace("bin/codex", "codex-resources/bwrap"): b"helper",
                prepare.CLI.replace("bin/codex", "bin/codex-code-mode-host"): b"host",
            }),
        }
        self.lock.write_text("".join(
            f"{group} {hashlib.sha256(self.files[name]).hexdigest()} {name}\n"
            for group, name in zip(("qg", "q", "g", "cli"), self.files)
        ))
        download = patch.object(prepare, "download", side_effect=self.fake_download)
        self.download = download.start()
        self.addCleanup(download.stop)

    def fake_download(self, url, dest):
        base = ("https://registry.npmjs.org/@openai/codex/-/" if url.endswith(".tgz")
                else "https://dl-cdn.alpinelinux.org/alpine/v3.22/")
        self.assertTrue(url.startswith(base))
        dest.write_bytes(self.files[url[len(base):]])

    def test_host_private_umask_does_not_break_guest_tools(self):
        old = os.umask(0o077)
        try:
            prepare.prepare(self.work, self.lock)
            self.assertEqual(os.umask(old), 0o077)
        finally:
            os.umask(old)
        guest = self.work / "guest"
        self.assertEqual((guest / "lib/common").stat().st_mode & 0o777, 0o644)
        for folder in ("lib", "opt/codex-package", "opt/codex-package/bin"):
            self.assertEqual((guest / folder).stat().st_mode & 0o777, 0o755)

    def test_prepare_and_rebuild_from_cache(self):
        for _ in range(2):
            prepare.prepare(self.work, self.lock)
            self.assertEqual(self.download.call_count, 4)
            self.assertEqual((self.work / "guest/lib/common").read_bytes(), b"guest")
            self.assertTrue((self.work / "guest/opt").is_dir())
            self.assertTrue((self.work / "guest/usr/local/bin").is_dir())
            self.assertEqual((self.work / "codex").read_bytes(), b"cli")
            self.assertEqual((self.work / "codex").stat().st_mode & 0o777, 0o755)
            root = self.work / "guest/opt/codex-package"
            self.assertEqual((root / "bin/codex").read_bytes(), b"cli")
            self.assertTrue((root / "codex-package.json").is_file())
            self.assertEqual((root / "codex-path/rg").stat().st_mode & 0o777, 0o755)
            self.assertEqual((root / "codex-resources/bwrap").read_bytes(), b"helper")
            self.assertEqual((root / "bin/codex-code-mode-host").read_bytes(), b"host")
            with tarfile.open(self.work / "q.tar") as packed:
                files = {item.name: packed.extractfile(item).read()
                         for item in packed if item.isfile()}
            self.assertEqual(files, {"lib/common": b"base", "usr/lib/q": b"lib",
                                     "usr/bin/qemu-system-aarch64": b"qemu"})

    def test_bad_layout_never_published(self):
        for key in ("bin/codex", "../outside"):
            src = self.work / "codex-0.180.0-linux-arm64.tgz"
            src.write_bytes(archive({prepare.CLI.replace("bin/codex", key): b"bad"}))
            with self.assertRaises(ValueError):
                prepare.extract_cli(src, self.work / "test" / key.split("/")[0].replace("..", "bad"))
            self.assertFalse((self.work / "test/outside").exists())

    def test_corrupt_download_never_enters_cache(self):
        self.files["main/aarch64/shared.apk"] = b"bad"
        with self.assertRaisesRegex(ValueError, "shared.apk"):
            prepare.prepare(self.work, self.lock)
        self.assertFalse((self.work / "mirror/main/aarch64/shared.apk").exists())

    def test_corrupt_cached_archive_blocks_extraction(self):
        cli = self.work / "codex-download/codex-0.180.0-linux-arm64.tgz"
        cli.parent.mkdir()
        cli.write_bytes(b"bad")
        with patch("subprocess.run") as run, self.assertRaisesRegex(ValueError, "codex"):
            prepare.prepare(self.work, self.lock)
        run.assert_not_called()
        self.assertEqual(self.download.call_count, 3)


if __name__ == "__main__":
    unittest.main()
