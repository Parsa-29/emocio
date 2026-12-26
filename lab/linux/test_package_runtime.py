import gzip
import hashlib
import shutil
import struct
import tempfile
import unittest
from pathlib import Path

import image
from package_runtime import pack, select_libs


class RuntimePackagingTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("mke2fs"), "mke2fs required to build the guest")
    def test_workspace_seed_is_a_journaled_128_mib_ext4_image(self):
        with tempfile.TemporaryDirectory() as folder:
            disk = Path(folder) / "workspace.ext4"
            image.workspace_seed(disk)
            self.assertEqual(disk.stat().st_size, 128 * 1024 * 1024)
            with disk.open("rb") as raw:
                raw.seek(1024)
                superblock = raw.read(1024)
            self.assertEqual(struct.unpack_from("<H", superblock, 0x38)[0], 0xEF53)
            self.assertTrue(struct.unpack_from("<I", superblock, 0x5C)[0] & 0x4)  # HAS_JOURNAL
            self.assertTrue(struct.unpack_from("<I", superblock, 0x60)[0] & 0x40)  # EXTENTS

    def test_session_files_include_fixture_and_never_include_verifier(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            scripts = root / "linux"
            opt = root / "opt"
            scripts.mkdir()
            opt.mkdir()
            for name in ("agent.py", "tunnel.py", "projects.py", "live_task.py", "github_repo.py", "workspace.py", "codex_check.py"):
                (scripts / name).write_text(name)
            (root / "checkout").mkdir()
            (root / "checkout/shipping.py").write_bytes(b"sample")
            (root / "control").mkdir()
            (root / "control/verify.py").write_bytes(b"host verifier")
            image.install_session_files(scripts, opt)
            self.assertEqual({f.name for f in opt.iterdir()},
                             {"agent.py", "tunnel.py", "projects.py", "live_task.py", "github_repo.py", "workspace.py", "fixture.py", "codex_protocol.py"})
            self.assertEqual((opt / "fixture.py").read_bytes(), b"sample")
            (opt / "verify.py").touch()
            with self.assertRaises(ValueError):
                image.install_session_files(scripts, opt)

    def test_assets_are_compressed_with_original_length_and_digest(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder).resolve()
            content = bytes(range(256)) * 5000
            (root / 'Image').write_bytes(content)
            line = pack(root / 'Image', root)
            self.assertEqual(line, f"Image {len(content)} {hashlib.sha256(content).hexdigest()}")
            with gzip.open(root / 'Image.acimg') as stream:
                self.assertEqual(stream.read(), content)

    def test_missing_transitive_library_stops_packaging(self):
        with self.assertRaisesRegex(ValueError, "libabsent.so.1"):
            select_libs({}, ["libabsent.so.1"], lambda path: [])

    def test_alias_and_transitive_dependencies(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder).resolve()
            a = root / "liba.so.2"
            a.touch()
            (root / "liba.so").symlink_to(a.name)
            b = root / "libb.so"
            b.touch()
            libs = {p.name: p for p in root.iterdir()}
            result = select_libs(libs, ["liba.so"], lambda p: [b.name] if p == a else ["liba.so"])
            self.assertEqual(result, {"liba.so": a, "libb.so": b})
