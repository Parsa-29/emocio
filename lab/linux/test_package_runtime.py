import gzip
import hashlib
import tempfile
import unittest
from pathlib import Path

from package_runtime import pack, select_libs


class RuntimePackagingTest(unittest.TestCase):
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
