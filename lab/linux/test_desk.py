"""Local guest tests. No accounts, providers, remote repositories or app data."""
import base64
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import desk


def wire(data):
    return base64.urlsafe_b64encode(data).decode().rstrip('=')


class DeskTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.app = self.root / 'shop'
        self.app.mkdir()
        (self.root / '.active').write_text('shop\n')
        self.git('init', '--shared=group', '-qb', 'main')

    def tearDown(self):
        while desk.WORKERS:
            desk.WORKERS.pop().wait(timeout=5)

    def git(self, *args):
        return subprocess.check_output(['git', *args], cwd=self.app, env=desk.environment(), stderr=subprocess.DEVNULL).strip()

    def ask(self, op, **kwargs):
        request = {'id':'demo', 'project':'shop', 'op':op, **kwargs}
        return desk.respond(wire(json.dumps(request).encode()), self.root)

    def good(self, op, **kwargs):
        result = self.ask(op, **kwargs)
        self.assertTrue(result['ok'], result)
        return result['data']

    def bad(self, op, **kwargs):
        result = self.ask(op, **kwargs)
        self.assertFalse(result['ok'], result)
        self.assertNotIn('data', result)

    def test_wire_and_invalid_frames(self):
        for payload in ['!!', 'x'*4000, wire(b'[]'), wire(b'{"id":1}'), wire(b'{"id":"a","op":{}}')]:
            self.assertFalse(desk.respond(payload, self.root)['ok'])
        reply = subprocess.check_output([sys.executable, '-I', '-S', '-B', desk.__file__, '!'])
        self.assertRegex(reply, br'^EMOCIO-DESK:[a-zA-Z0-9_-]+\n$')
        self.bad('read', project='other', path='text')
        self.bad('list', offset=-1)

    def test_listing_read_and_stale_edits(self):
        path = self.app/'source.txt'
        path.write_text('Привет')
        (self.app/'.env').write_text('private')
        (self.app/'link').symlink_to(path)
        self.assertEqual(self.good('list')['files'], ['source.txt'])
        r = self.good('read', path='source.txt')
        self.assertEqual(r['content'], wire(path.read_bytes()))
        write = dict(path='source.txt', content=wire(b'next'), base=r['sha'])
        self.bad('write', **write)
        self.good('write', confirm=True, **write)
        self.bad('write', confirm=True, **write)
        self.assertEqual(path.read_bytes(), b'next')
        self.bad('read', path='source.txt', offset=8)
        self.bad('write', path='source.txt', confirm=True, content=wire(b'a'), base='')
        self.good('write', path='lib/new', confirm=True, content=wire(b'abc'), base='')
        self.assertEqual((self.app/'lib/new').read_bytes(), b'abc')

    def test_links_secrets_and_bad_paths_refused(self):
        (self.root/'private').write_bytes(b'external')
        (self.app/'link').symlink_to(self.root/'private')
        (self.app/'up').symlink_to(self.root)
        (self.app/'hard').hardlink_to(self.root/'private')
        (self.app/'regular').write_bytes(b'password=hunter2')
        for path in ['link', 'up/private', 'hard', 'regular', '.env', 'prod.env.local', '.git/config', '../private', '/tmp', 'x\0a', 'token.txt']:
            self.bad('read', path=path)
            self.bad('write', path=path, base='', confirm=True, content=wire(b'wrong'))
        for raw in [b'\x00', b'\xff', b'password=private', b'postgres://demo:synthetic@db.invalid/test', b'a' * 1281]:
            self.bad('write', path='file', base='', confirm=True, content=wire(raw))
        self.assertFalse((self.app/'file').exists())
        self.assertEqual((self.root/'private').read_bytes(), b'external')

    def test_chunk_sequence_is_bound_to_target_and_final_is_atomic(self):
        step = dict(confirm=True, base='', transfer='one', content=wire(b'a'*1280), final=False)
        self.assertEqual(self.good('write', path='f', offset=0, **step)['offset'], 1280)
        self.assertFalse((self.app/'f').exists())
        self.bad('write', path='f', offset=1, **step)
        self.bad('write', path='g', offset=1280, **step)
        for i in range(1,5):
            self.good('write', path='f', offset=1280*i, **step)
        step.update(final=True)
        r = self.good('write', path='f', offset=6400, **step)
        self.assertEqual(r['sha'], hashlib.sha256(b'a'*7680).hexdigest())
        self.assertEqual(self.good('read', path='f', offset=6144)['content'], wire(b'a'*1536))
        self.bad('write', path='f', offset=6400, **step)

    def test_git_explicit_single_file_commit_diff_branch_and_hooks(self):
        hook = self.app/'.git/hooks/pre-commit'
        hook.parent.mkdir(exist_ok=True)
        hook.write_text('#!/bin/sh\nexit 1\n')
        hook.chmod(0o755)
        (self.app/'notes').write_text('original')
        (self.app/'other').write_text('unrelated')
        self.git('add', 'other')
        self.assertIn('notes', self.good('status')['text'])
        self.bad('commit', path='notes', message='test')
        self.bad('commit', path='notes', message='test', confirm=True)
        data = self.good('commit', path='notes', base=desk.digest(b'original'), message='test', confirm=True)
        self.assertEqual(self.git('diff', '--cached', '--name-only'), b'other')
        self.assertEqual(data['branch'], 'main')
        self.assertEqual(self.git('ls-tree', '--name-only', 'HEAD'), b'notes')
        (self.app/'notes').write_text('edited')
        self.assertIn('+edited', self.good('diff', path='notes')['text'])
        self.assertEqual(self.good('branch', name='topic', confirm=True)['branch'], 'topic')
        self.bad('branch', name='--help', confirm=True)
        (self.app/'notes').write_text('token=something')
        self.bad('commit', path='notes', message='test', confirm=True)
        self.bad('diff', path='notes')

    def test_git_fails_closed_on_unsafe_config_and_remote(self):
        self.git('remote', 'add', 'origin', 'https://github.com/demo/fixture.git')
        self.assertEqual(self.good('status')['remote'], 'https://github.com/demo/fixture.git')
        self.bad('push', confirm=True, remote='other', branch='main', head='stale')
        self.git('config', 'filter.custom.clean', 'false')
        self.bad('status')

    def test_check_job_history_and_replay(self):
        self.bad('start', kind='check')
        self.bad('start', kind='shell', confirm=True)
        self.good('start', kind='check', confirm=True)
        for _ in range(100):
            jobs = self.good('jobs')['jobs']
            if jobs[0]['state'] != 'running':
                break
            time.sleep(.03)
        self.assertEqual(len(jobs), 1)
        self.assertEqual(jobs[0]['state'], 'completed', jobs)
        self.bad('start', kind='check', confirm=True)
        self.bad('stop', job='demo', confirm=True)
        self.bad('stop', job='../other', confirm=True)

    def test_stop_fake_agent_without_command_replay(self):
        # Substitute a harmless sleep for the entire fixed agent process.
        with patch.object(desk, 'job_command', return_value=[sys.executable, '-I', '-c', 'import time;time.sleep(8)']):
            self.good('start', kind='claude', confirm=True)
            self.bad('start', kind='claude', id='second', confirm=True)
            self.bad('stop', job='demo')
            self.good('stop', job='demo', confirm=True)
            for _ in range(100):
                state = self.good('jobs')['jobs'][0]['state']
                if state == 'stopped':
                    break
                time.sleep(.03)
            self.assertEqual(state, 'stopped')

    def test_stdin_does_not_echo_private_input(self):
        raw = wire(b'{"id":"case","op":"unknown","more":"private"}')
        data = subprocess.check_output([sys.executable, '-I', '-S', '-B', desk.__file__, '--stdin'],
                                       input=raw.encode())
        value = json.loads(desk.decode(data.split(b':')[1].decode().strip()))
        self.assertEqual(value['id'], 'case')
        self.assertFalse(value['ok'])
        self.assertNotIn('private', str(value))

    def test_refuse_untrusted_git_and_stale_destination(self):
        (self.app / 'notes').write_text('safe')
        self.good('commit', path='notes', base=desk.digest(b'safe'), message='first', confirm=True)
        url = 'https://github.com/demo/store.git'
        self.git('remote', 'add', 'origin', url)
        state = self.good('status')
        args = dict(remote=url, branch='main', head=state['head'])
        # Replace the network boundary. Never execute git push in tests.
        original = desk.git
        seen = []
        def offline(*params, **kwargs):
            if params[0] == 'push':
                seen.append(params)
                return ''
            return original(*params, **kwargs)
        with patch.object(desk, 'git', side_effect=offline):
            env = self.root / '.project-env'
            env.mkdir(mode=0o700)
            project = env / 'shop'
            self.bad('push', **args, confirm=True)
            project.write_text('EMOCIO_PUSH_ORIGIN=' + url + '.other\nEMOCIO_PUSH_TOKEN=fixture_demo')
            project.chmod(0o600)
            self.bad('push', **args, confirm=True)
            project.write_text('EMOCIO_PUSH_ORIGIN=' + url + '\nEMOCIO_PUSH_TOKEN=fixture_demo')
            self.bad('push', **args)
            self.bad('push', **dict(args, branch='changed'), confirm=True)
            self.assertFalse(seen)
            self.good('push', **args, confirm=True)
            self.assertEqual(seen[0][-2:], (url, state['head'] + ':refs/heads/main'))
            self.git('config', 'url.https://example.invalid/.insteadOf', url)
            self.bad('push', **args, confirm=True)
            self.assertEqual(len(seen), 1)

    def test_old_lease_is_interrupted_not_resumed(self):
        folder = self.root / '.desk/shop'
        folder.mkdir(parents=True)
        desk.save_record(folder, dict(id='past', kind='check', state='running', started=0, code=None))
        jobs = self.good('jobs')['jobs']
        self.assertEqual(jobs[0]['state'], 'interrupted')
        self.bad('start', kind='check', id='past', confirm=True)

    def test_commit_stale_staged_and_ignored(self):
        file = self.app / 'notes'
        file.write_text('first')
        args = dict(path='notes', message='save', confirm=True, base=desk.digest(b'first'))
        self.good('commit', **args)
        head = self.git('rev-parse', 'HEAD')
        file.write_text('second')
        self.bad('commit', **args)
        self.assertEqual(self.git('diff', '--cached', '--name-only'), b'')
        self.git('add', 'notes')
        file.write_text('third')
        self.bad('commit', **dict(args, base=desk.digest(b'third')))
        self.assertEqual(self.git('show', ':notes'), b'second')
        self.assertEqual(self.git('rev-parse', 'HEAD'), head)
        (self.app/'.gitignore').write_text('ignored')
        (self.app/'ignored').write_text('first')
        self.bad('commit', **dict(args, path='ignored'))

    def test_commit_only_hashes_reviewed_data(self):
        path = self.app / 'notes'
        path.write_text('reviewed')
        original = desk.contents
        def changing(name):
            data = original(name)
            path.write_text('changed')
            return data
        with patch.object(desk, 'contents', side_effect=changing):
            result = self.ask('commit', path='notes', base=desk.digest(b'reviewed'), confirm=True, message='save')
        if result['ok']:
            self.assertEqual(self.git('show', 'HEAD:notes'), b'reviewed')
        else:
            self.assertEqual(self.git('ls-files'), b'')
        self.assertEqual(path.read_text(), 'changed')

    def test_push_credential_is_project_bound_and_never_in_argv(self):
        (self.app / 'notes').write_text('safe')
        self.good('commit', path='notes', base=desk.digest(b'safe'), message='test', confirm=True)
        url = 'https://github.com/demo/store.git'
        self.git('remote', 'add', 'origin', url)
        args = dict(remote=url, branch='main', head=self.good('status')['head'], confirm=True)
        env = self.root / '.project-env'
        env.mkdir(mode=0o700)
        other = env / 'another'
        other.write_text('EMOCIO_PUSH_ORIGIN=' + url + '\nEMOCIO_PUSH_TOKEN=fixture_demo')
        other.chmod(0o600)
        target = env / 'shop'
        token = base64.b64encode(b'x-access-token:fixture_demo').decode()
        original = subprocess.Popen
        seen = []
        def offline(cmd, **kwargs):
            if 'push' in cmd:
                self.assertNotIn(token, str(cmd))
                self.assertNotIn('fixture_demo', str(cmd))
                cfg = kwargs['env']
                self.assertEqual(cfg['GIT_CONFIG_KEY_0'], 'http.' + url + '.extraHeader')
                self.assertEqual(cfg['GIT_CONFIG_VALUE_0'], 'Authorization: Basic ' + token)
                seen.append(1)
                return original(['/usr/bin/true'], **kwargs)
            self.assertNotIn(token, str(kwargs))
            return original(cmd, **kwargs)
        with patch.object(subprocess, 'Popen', side_effect=offline):
            self.bad('push', **args)
            target.symlink_to(other)
            self.bad('push', **args)
            target.unlink()
            target.write_text(other.read_text())
            target.chmod(0o644)
            self.bad('push', **args)
            self.assertFalse(seen)
            target.chmod(0o600)
            result = self.good('push', **args)
            self.assertEqual(seen, [1])
            self.assertNotIn(token, str(result))
            self.assertNotIn(token, (self.app/'.git/config').read_text())

    def test_background_git_shares_worker_child_group_for_stop(self):
        original = subprocess.Popen
        def inspect(cmd, **kwargs):
            self.assertFalse(kwargs.get('start_new_session', False))
            return original(cmd, **kwargs)
        with patch.object(desk, 'CHECK_PROCESS', True, create=True), patch.object(subprocess, 'Popen', side_effect=inspect):
            desk.git('version')

    def test_stop_reaches_a_running_fsck_child(self):
        shim = self.root / 'git'
        ready = self.root / 'started'
        stopped = self.root / 'terminated'
        shim.write_text(f'''#!{sys.executable}
import signal, sys, time
from pathlib import Path
assert 'fsck' in sys.argv
def done(*unused):
    Path({str(stopped)!r}).touch()
    sys.exit(0)
signal.signal(signal.SIGTERM, done)
Path({str(ready)!r}).touch()
time.sleep(8)
''')
        shim.chmod(0o700)
        runner = f'''import sys
sys.path.insert(0, {str(Path(desk.__file__).parent)!r})
import desk
desk.CHECK_PROCESS = True
desk.environment = lambda: {{"PATH":{str(self.root)!r}}}
desk.git("fsck", "--connectivity-only")
'''
        with patch.object(desk, 'job_command', return_value=[sys.executable, '-I', '-c', runner]):
            self.good('start', kind='codex', confirm=True)
            for _ in range(100):
                if ready.exists():
                    break
                time.sleep(.03)
            self.assertTrue(ready.exists())
            self.good('stop', job='demo', confirm=True)
            for _ in range(100):
                if stopped.exists():
                    break
                time.sleep(.03)
            self.assertTrue(stopped.exists())
