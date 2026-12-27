import base64
import hashlib
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
import terminal

def body(path='src/a.js',contents=b'hello'):
    return json.dumps([[path,base64.b64encode(contents).decode()]]).encode()

def frame(data,start=0,stop=None):
    return hashlib.sha256(data).digest()+struct.pack('!II',len(data),start)+data[start:stop]

class UploadTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name)
        self.assertTrue(hasattr(terminal, "Inbox"))
        self.box=terminal.Inbox(self.root)

    def test_resume_and_no_shell(self):
        data=body()
        packet=frame(data,0,10)
        pending=bytearray()
        output=bytearray()
        terminal.consume(bytearray(terminal.HEADER.pack(6,len(packet))+packet), -1, pending, self.box, output)
        self.assertFalse(pending)
        self.assertFalse(output)
        self.assertFalse(self.box.chunk(packet))
        self.assertIn(b'Ready',self.box.chunk(frame(data,10)))
        self.assertEqual((self.root/'incoming/src/a.js').read_bytes(),b'hello')
        self.assertIn(b'pending',self.box.chunk(frame(body('other'))))
        self.assertFalse((self.root/'incoming/other').exists())

    def test_reject_names_digests_and_size(self):
        for name in ['../evil','a//b','/absolute','foo/../bad','bad\\name','x/.git/x','x/.env','id_rsa','test.pem','a;cmd']:
            self.assertIn(b'rejected',self.box.chunk(frame(body(name))),name)
        data=frame(body())
        for packet in [data[:-1]+b'X',data[:32]+struct.pack('!II',12*1024*1024+1,0)+b'X',frame(body(),3),frame(b'[["a","QQ=="],["a","QQ=="]]')]:
            self.assertIn(b'rejected',self.box.chunk(packet))
        self.assertFalse((self.root/'incoming').exists())

    def test_secret_or_binary_does_not_leak(self):
        for raw in [b'-----BEGIN PRIVATE KEY-----',b'zero\\x00byte'.replace(b'\\x00',bytes(1))]:
            result=self.box.chunk(frame(body(contents=raw)))
            self.assertIn(b'rejected',result)
            self.assertNotIn(raw,result)

    def test_repair_only_damaged_and_missing_blocks(self):
        data = body(contents=b'a' * 21000)
        first = frame(data, 0, 12000)
        self.assertFalse(self.box.chunk(first))
        self.assertFalse(self.box.chunk(frame(data, 12000, 24000)[:-1]+b'!'))
        request = first[:36] + b'\xff'*4 + b''.join(
            hashlib.sha256(data[i:i+12000]).digest() for i in range(0,len(data),12000))
        self.assertEqual(self.box.chunk(request), b'\x1b]7718;'+hashlib.sha256(data).hexdigest().encode()+b';12000\x07')
        self.assertFalse(self.box.chunk(frame(data,12000,24000)))
        self.assertIn(b'Ready', self.box.chunk(frame(data,24000)))

    def test_snapshot_blocks_secrets_and_links(self):
        import subprocess, sys
        (self.root/'bad').write_text('token=fixture-private')
        (self.root/'link').symlink_to('bad')
        for path in ['bad','link','.env','../a','credentials.json','cookies.txt']:
            result = subprocess.run([sys.executable,'-I','-B',Path(__file__).with_name('project_sync.py').resolve(),
                                     path,'--confirm'],cwd=self.root,capture_output=True)
            self.assertEqual(result.returncode,1)
            self.assertFalse(result.stdout)
            self.assertNotIn(b'fixture-private',result.stderr)

    def test_completed_but_corrupt_upload_preserves_verified_prefix(self):
        data = body(contents=b'x' * 12000)
        self.assertFalse(self.box.chunk(frame(data,0,12000)))
        self.assertIn(b'rejected', self.box.chunk(frame(data,12000)[:-1]+b'!'))
        request = frame(data)[:36] + b'\xff'*4 + b''.join(
            hashlib.sha256(data[i:i+12000]).digest() for i in range(0,len(data),12000))
        self.assertTrue(self.box.chunk(request).endswith(b';12000\x07'))
        self.assertIn(b'Ready', self.box.chunk(frame(data,12000)))

    def test_multi_megabyte_repair_keeps_single_frame_limit(self):
        # A hash per 12k packet would exceed a single frame here.
        rows = {f'src/module{i}.js': b'// hello\n' * 420 for i in range(1100)}
        data = json.dumps([[k, base64.b64encode(v).decode()] for k,v in rows.items()]).encode()
        digest = hashlib.sha256(data).digest()
        def packet(offset, payload):
            return digest + struct.pack('!II', len(data), offset) + payload
        for start in range(0, 1260000, 12000):
            self.assertEqual(self.box.chunk(packet(start, data[start:start+12000])), b'')
        hashes = b''.join(hashlib.sha256(data[i:i+48000]).digest()
                          for i in range(0,len(data),48000))
        probe = packet(0xffffffff, hashes)
        self.assertLessEqual(len(probe),12040)
        self.assertTrue(self.box.chunk(probe).endswith(b';1248000\x07'))
        for start in range(1248000, len(data), 12000):
            result = self.box.chunk(packet(start, data[start:start+12000]))
        self.assertIn(b'Ready: 1100 files', result)
        self.assertEqual(rows, {str(p.relative_to(self.root/'incoming')):p.read_bytes()
                                for p in (self.root/'incoming/src').iterdir()})

    def test_upload_limits_are_atomic(self):
        for invalid in [
            [[f'file{i}',''] for i in range(2049)],
            [['file', base64.b64encode(b'a' * 1048577).decode()]],
            [['Dir/a', 'YQ=='], ['dir/b', 'Yg==']],
        ]:
            with self.assertRaises(ValueError):
                self.box.stage(invalid)
            self.assertFalse((self.root/'incoming').exists())
