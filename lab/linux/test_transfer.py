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
        for packet in [data[:-1]+b'X',data[:32]+struct.pack('!II',393217,0)+b'X',frame(body(),3),frame(b'[["a","QQ=="],["a","QQ=="]]')]:
            self.assertIn(b'rejected',self.box.chunk(packet))
        self.assertFalse((self.root/'incoming').exists())

    def test_secret_or_binary_does_not_leak(self):
        for raw in [b'-----BEGIN PRIVATE KEY-----',b'zero\\x00byte'.replace(b'\\x00',bytes(1))]:
            result=self.box.chunk(frame(body(contents=raw)))
            self.assertIn(b'rejected',result)
            self.assertNotIn(raw,result)
