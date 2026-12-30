import os,struct,tempfile,unittest
from pathlib import Path
import terminal
import project_env

class ChannelTest(unittest.TestCase):
    def test_workspace_never_reaches_pty(self):
        for kind in (8,9):
            data=b'0123456789abcdef'+b'X'
            frame=bytearray(terminal.HEADER.pack(kind,len(data))+data)
            writes=[]
            shell=bytearray()
            terminal.consume(frame,0,shell,workspace=lambda k,b:writes.append((k,b)))
            self.assertEqual([(kind,data)],writes)
            self.assertFalse(shell)
            self.assertFalse(frame)

    def test_legacy_rejects_new_frames(self):
        with self.assertRaises(ValueError):
            terminal.consume(bytearray(terminal.HEADER.pack(8,17)+bytes(17)),0,bytearray())

    def test_reserved_push_values_never_reach_project_commands(self):
        data = {'APP':'sample','EMOCIO_PUSH_TOKEN':'synthetic','EMOCIO_PUSH_ORIGIN':'demo'}
        self.assertEqual(project_env.command_values(data),{'APP':'sample'})

    def test_vars(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            project_env.change(root,b'demo\nEXAMPLE_VALUE=synthetic=value')
            self.assertEqual(project_env.read(root,'demo'),{'EXAMPLE_VALUE':'synthetic=value'})
            self.assertEqual((root/'demo').stat().st_mode & 0o777,0o600)
            for key in (b'PATH',b'LD_PRELOAD',b'PYTHONPATH',b'BASH_ENV',b'GIT_DIR',b'NODE_OPTIONS',b'HTTP_PROXY',b'x-y'):
                with self.assertRaises(ValueError):project_env.change(root,b'demo\n'+key+b'=example')
            for bad in [b'../x\nA=x',b'foo\nA=x\nA=y',b'foo\nA=\x00',b'foo\nBAD']:
                with self.assertRaises(ValueError):project_env.change(root,bad)
            project_env.change(root,b'demo\n')
            self.assertFalse((root/'demo').exists())
