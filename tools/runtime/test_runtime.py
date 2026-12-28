import base64
import contextlib
import gzip
import hashlib
import http.client
import io
from pathlib import Path
import subprocess
import tempfile
import threading
import unittest


HERE = Path(__file__).resolve().parent
BLOCK = 256 * 1024
NAMES = ('Image', 'initrd', 'linux.ext4', 'workspace.ext4', 'terminal.ext4')


def sha(data):
    return hashlib.sha256(data).hexdigest()


class CatalogTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.classes = temp.name
        subprocess.run(['javac', '--release', '17', '-Xlint:all', '-Werror',
                        '-d', cls.classes, HERE / 'Catalog.java'], check=True)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.assets = Path(tmp.name) / 'in'
        self.assets.mkdir()
        self.feed = Path(tmp.name) / 'out'
        self.rows = []
        self.expected = b'emocio-1 1\n'
        for name in NAMES:
            data = name.encode() + bytes(BLOCK * 3 - len(name) + 7)
            packed = gzip.compress(data)
            (self.assets / (name + '.acimg')).write_bytes(packed)
            row = f'{name} {len(data)} {sha(data)}'
            self.rows.append(row + '\n')
            self.expected += f'{row} {len(packed)} {sha(packed)} {BLOCK + 7}\n'.encode()
        (self.assets / 'manifest.txt').write_text(''.join(self.rows[:4]))
        (self.assets / 'terminal.txt').write_text(''.join(self.rows[:3] + self.rows[4:]))

    def run_catalog(self, version='1', mode='--lab', ok=True):
        result = subprocess.run(['java', '-cp', self.classes, 'Catalog', self.assets,
                                 self.feed, version, mode], capture_output=True)
        self.assertEqual(result.returncode == 0, ok, result.stderr)
        if not ok:
            self.assertFalse(self.feed.exists())

    def test_signed_catalog(self):
        self.run_catalog()
        self.assertEqual((self.feed / 'catalog.txt').read_bytes(), self.expected)
        self.assertEqual({p.name for p in self.feed.iterdir()},
                         {row.split()[4] + '.' + row.split()[0] + '.acimg' for row in self.expected.decode().splitlines()[1:]} | {'catalog.txt', 'catalog.sig', 'public.txt'})
        for n in NAMES:
            name = n + '.acimg'
            self.assertEqual((self.assets / name).read_bytes(), (self.feed / (sha((self.assets / name).read_bytes()) + '.' + name)).read_bytes())
        key = (self.feed / 'public.txt').read_bytes().strip()
        self.assertEqual(len(base64.b64decode(key, validate=True)), 91)
        pem = self.assets / 'public.pem'
        pem.write_bytes(b'-----BEGIN PUBLIC KEY-----\n' + key + b'\n-----END PUBLIC KEY-----\n')
        sig = self.assets / 'sig.der'
        sig.write_bytes(base64.b64decode((self.feed / 'catalog.sig').read_bytes().strip(), validate=True))
        verify = ['openssl', 'dgst', '-sha256', '-verify', pem, '-signature', sig]
        subprocess.run(verify, input=self.expected, check=True, capture_output=True)
        self.assertNotEqual(subprocess.run(verify, input=self.expected + b' ', capture_output=True).returncode, 0)

    def test_unsigned(self):
        self.run_catalog(mode='--unsigned')
        self.assertEqual((self.feed / 'catalog.txt').read_bytes(), self.expected)
        self.assertFalse((self.feed / 'catalog.sig').exists())
        self.assertFalse((self.feed / 'public.txt').exists())

    def test_full_final_zero_block_and_existing_feed(self):
        data = bytes(BLOCK * 2)
        packed = gzip.compress(data)
        (self.assets / 'terminal.ext4.acimg').write_bytes(packed)
        row = f'terminal.ext4 {len(data)} {sha(data)}'
        (self.assets / 'terminal.txt').write_text(''.join(self.rows[:3]) + row + '\n')
        self.run_catalog('9223372036854775807', mode='--unsigned')
        text = (self.feed / 'catalog.txt').read_text()
        self.assertTrue(text.endswith(f'{row} {len(packed)} {sha(packed)} {BLOCK}\n'))
        result = subprocess.run(['java', '-cp', self.classes, 'Catalog', self.assets,
                                 self.feed, '1', '--lab'], capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual((self.feed / 'catalog.txt').read_text(), text)

    def test_rejects_invalid_versions(self):
        for version in ('0', '-1', '01', '9223372036854775808'):
            self.run_catalog(version, ok=False)

    def test_rejects_extra_missing_and_mismatched_rows(self):
        terminal = self.assets / 'terminal.txt'
        good = terminal.read_text()
        for bad in (good + self.rows[0], good[:-len(self.rows[4])],
                    good.replace('Image ', 'Image 9'), good.replace('terminal.ext4', '../root')):
            terminal.write_text(bad)
            self.run_catalog(ok=False)

    def test_rejects_mismatched_payloads(self):
        dest = self.assets / 'terminal.ext4.acimg'
        for data in (b'broken', gzip.compress(b'short'), gzip.compress(bytes(BLOCK * 3 + 7)),
                     gzip.compress(bytes(BLOCK * 3 + 8))):
            dest.write_bytes(data)
            self.run_catalog(ok=False)


class ServerTest(unittest.TestCase):
    def setUp(self):
        import serve
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.data = bytes(range(256)) * 16384 + b'end'
        (root / (sha(self.data) + '.linux.ext4.acimg')).write_bytes(self.data)
        (root / 'public.txt').write_bytes(b'key')
        (root / 'Image.acimg').symlink_to(root / 'public.txt')
        self.logs = io.StringIO()
        self.enterContext(contextlib.redirect_stdout(self.logs))
        self.enterContext(contextlib.redirect_stderr(self.logs))
        self.server = serve.Server(root, interrupt_once=True, port=0)
        self.addCleanup(self.server.server_close)
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True)
        thread.start()
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)

    def request(self, span=None, path=None):
        if path is None:
            path = '/' + sha(self.data) + '.linux.ext4.acimg'
        conn = http.client.HTTPConnection(*self.server.server_address, timeout=5)
        self.addCleanup(conn.close)
        conn.request('GET', path, headers={'Range': span} if span else {})
        return conn.getresponse()

    def test_interruption_and_resume(self):
        self.assertEqual(self.server.server_address[0], '127.0.0.1')
        response = self.request()
        self.assertEqual(response.status, 200)
        with self.assertRaises(http.client.IncompleteRead) as err:
            response.read()
        prefix = err.exception.partial
        self.assertEqual(len(prefix), 4 * 1024 * 1024)
        rest = self.request(f'bytes={len(prefix)}-')
        self.assertEqual(rest.status, 206)
        self.assertEqual(rest.getheader('Content-Range'), 'bytes 4194304-4194306/4194307')
        self.assertEqual(prefix + rest.read(), self.data)
        self.assertEqual(self.request().read(), self.data)

    def test_limits_and_logging(self):
        for path in ('/public.txt', '/../public.txt', '/catalog.txt?secret', '/Image.acimg'):
            self.assertEqual(self.request(path=path).status, 404)
        for bad in ('bytes=9999999-', 'bytes=2-1', 'bytes=0-1,4-5', 'secret'):
            self.assertEqual(self.request(bad).status, 416)
        self.assertNotIn('secret', self.logs.getvalue())
        response = self.request('bytes=1-3')
        self.assertEqual(response.status, 206)
        self.assertEqual(response.read(), self.data[1:4])
