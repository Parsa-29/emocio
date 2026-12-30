"""One bounded workspace request per invocation. No listener or shell evaluation."""
import base64
import contextlib
import fcntl
import hashlib
import json
import os
from pathlib import Path
import pwd
import re
import select
import signal
import stat
import subprocess
import sys
import tempfile
import time

if __name__ == '__main__':
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import project_sync
import project_env

ROOT = Path('/projects')
SELF = str(Path(__file__).resolve())
ID = re.compile(r'[A-Za-z0-9_-]{1,64}')
NAME = re.compile(r'[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}')
REMOTE = re.compile(r'https://github\.com/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}')
DIRECTORY = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
PYTHON = ['/run/emocio/python3', '-I', '-S', '-B']
LIMIT = 262144
# CLI exits immediately. In-process tests wait on these handles.
WORKERS = []
CHECK_PROCESS = False


class Refused(Exception):
    pass


def require(condition, reason='Invalid request'):
    if not condition:
        raise Refused(reason)


def encode(raw):
    return base64.urlsafe_b64encode(raw).decode().rstrip('=')


def decode(text):
    require(isinstance(text, str) and re.fullmatch(r'[a-zA-Z0-9_-]*', text))
    return base64.b64decode(text + '=' * (-len(text) % 4), altchars=b'-_', validate=True)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def environment():
    env = {k: os.environ[k] for k in ('HTTPS_PROXY', 'https_proxy', 'HTTP_PROXY', 'http_proxy',
                                       'NO_PROXY', 'no_proxy') if k in os.environ}
    env.update(PATH='/run/emocio:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin', HOME='/run/acproject',
               LC_ALL='C', GIT_CONFIG_GLOBAL='/dev/null', GIT_CONFIG_NOSYSTEM='1',
               GIT_TERMINAL_PROMPT='0', GIT_ALLOW_PROTOCOL='https', GIT_LITERAL_PATHSPECS='1')
    return env


def drop_root():
    account = pwd.getpwnam('acproject')
    require(account.pw_uid > 0 and account.pw_gid > 0)
    os.setgroups([])
    os.setgid(account.pw_gid)
    os.setuid(account.pw_uid)
    os.umask(0o007)


@contextlib.contextmanager
def directory(folder, *, lock=False):
    fd = os.open(folder, DIRECTORY)
    try:
        if lock:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield fd
    finally:
        os.close(fd)


def number(value, maximum=LIMIT):
    require(type(value) is int and 0 <= value <= maximum)
    return value


def file_list(offset):
    files = []
    scanned = 0
    for parent, dirs, names, fd in os.fwalk('.', follow_symlinks=False):
        if len(parent) >= 182:
            dirs.clear()
            continue
        for item in dirs[:] + names:
            scanned += 1
            require(scanned <= 10000, 'Choose a smaller project')
            path = (Path(parent) / item).as_posix()
            try:
                project_sync.validate(path, None)
            except ValueError:
                if item in dirs:
                    dirs.remove(item)
                continue
            info = os.stat(item, dir_fd=fd, follow_symlinks=False)
            if stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= LIMIT:
                files.append(path)
    files.sort()
    return dict(files=files[offset:offset + 48], more=len(files) > offset + 48)


def contents(path):
    raw = project_sync.selected(path)
    if raw is not None:
        project_sync.validate(path, raw)
    return raw


def file_action(q, project, stage):
    path = q['path']
    project_sync.validate(path, None)
    offset = number(q.get('offset', 0))
    if q['op'] == 'read':
        raw = contents(path)
        require(raw is not None and offset <= len(raw), 'Missing file or invalid offset')
        return dict(content=encode(raw[offset:offset + 6144]), size=len(raw), sha=digest(raw))
    require(q['confirm'] is True)
    raw = decode(q['content'])
    require(len(raw) <= 1280 and (q['base'] == '' or re.fullmatch('[0-9a-f]{64}', q['base'])))
    if 'transfer' in q:
        require(ID.fullmatch(q['transfer']) and type(q['final']) is bool)
        # One private staging slot per project. Bind every chunk to the reviewed target.
        tag = digest(json.dumps([project, path, q['base'], q['transfer']]).encode()).encode()
        slot = stage / ('.partial-' + project)
        if offset == 0:
            with tempfile.NamedTemporaryFile(dir=stage, delete=False) as stream:
                stream.write(tag)
            os.replace(stream.name, slot)
        with os.fdopen(os.open(slot, os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK), 'r+b') as stream:
            info = os.fstat(stream.fileno())
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size == offset + 64
                    and stream.read(64) == tag and offset + len(raw) <= LIMIT, 'Upload changed, restart it')
            stream.seek(0, os.SEEK_END)
            stream.write(raw)
            if not q['final']:
                return dict(offset=offset + len(raw))
            stream.seek(64)
            raw = stream.read(LIMIT+1)
        slot.unlink()
    else:
        require(offset == 0)
    require(len(raw) <= LIMIT)
    project_sync.validate(path, raw)
    *parents, leaf = path.split('/')
    with contextlib.ExitStack() as stack:
        fd = stack.enter_context(directory('.'))
        for folder in parents:
            if q['base'] == '':
                with contextlib.suppress(FileExistsError):
                    os.mkdir(folder, 0o2770, dir_fd=fd)
            child = os.open(folder, DIRECTORY, dir_fd=fd)
            stack.callback(os.close, child)
            fd = child
        temp = '.desk-' + os.urandom(12).hex()
        with os.fdopen(os.open(temp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o660, dir_fd=fd), 'wb') as out:
            try:
                out.write(raw)
                out.flush()
                old = contents(path)
                if old is None:
                    require(q['base'] == '', 'File was removed')
                    os.fsync(out.fileno())
                    os.link(temp, leaf, src_dir_fd=fd, dst_dir_fd=fd, follow_symlinks=False)
                else:
                    require(digest(old) == q['base'], 'File changed, read again')
                    mode = os.stat(leaf, dir_fd=fd, follow_symlinks=False).st_mode
                    os.fchmod(out.fileno(), mode & 0o770)
                    os.fsync(out.fileno())
                    os.replace(temp, leaf, src_dir_fd=fd, dst_dir_fd=fd)
            finally:
                with contextlib.suppress(FileNotFoundError):
                    os.unlink(temp, dir_fd=fd)
    return dict(size=len(raw), sha=digest(raw))


def git(*args, optional=False, index=None, blob=None, authorization=None):
    env = environment()
    if index:
        env['GIT_INDEX_FILE'] = str(index)
    if authorization:
        require(args[0] == 'push' and REMOTE.fullmatch(args[-2]))
        env.update(GIT_CONFIG_COUNT='1', GIT_CONFIG_KEY_0='http.' + args[-2] + '.extraHeader',
                   GIT_CONFIG_VALUE_0=authorization)
    cmd = ['git', '-c', 'safe.directory=' + os.getcwd(), '-c', 'core.hooksPath=/dev/null',
           '-c', 'core.fsmonitor=false', '-c', 'commit.gpgSign=false', '-c', 'http.followRedirects=false',
           '-c', 'user.name=Emocio', '-c', 'user.email=local@example.invalid', *args]
    if blob is not None:
        require(args == ('hash-object', '-w', '--no-filters', '--stdin'))
        oid = subprocess.run(cmd, input=blob, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                             timeout=10, env=env, check=True).stdout.strip().decode('ascii')
        require(re.fullmatch('[0-9a-f]{40}', oid))
        return oid
    raw = bytearray()
    deadline = time.monotonic() + 25
    with subprocess.Popen(cmd, env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, start_new_session=not CHECK_PROCESS) as run:
        try:
            while True:
                left = deadline - time.monotonic()
                require(left > 0 and select.select([run.stdout], [], [], left)[0], 'Git timed out')
                data = os.read(run.stdout.fileno(), 8193 - len(raw))
                if not data:
                    break
                raw.extend(data)
                require(len(raw) <= 8192, 'Output too large. Review it in the terminal.')
            run.wait(timeout=max(0, deadline - time.monotonic()))
        finally:
            if run.poll() is None:
                with contextlib.suppress(ProcessLookupError):
                    if CHECK_PROCESS:
                        run.kill()
                    else:
                        os.killpg(run.pid, signal.SIGKILL)
        if optional and run.returncode == 1:
            return ''
        require(not run.returncode, 'Git refused the operation. Review it in the terminal.')
    text = raw.decode().rstrip('\n')
    require(not project_sync.SECRET.search(text), 'Sensitive output withheld')
    return text


def repository():
    # Reject worktree redirects and custom drivers, includes, aliases, helpers and URL rewriting.
    require(stat.S_ISDIR(os.lstat('.git').st_mode))
    config = os.lstat('.git/config')
    require(stat.S_ISREG(config.st_mode) and config.st_nlink == 1 and config.st_size <= 16384)
    for key in git('config', '--no-includes', '--local', '--name-only', '--list').splitlines():
        require(re.fullmatch(r'core\.(repositoryformatversion|bare|ignorecase|filemode|sharedrepository|'
                             r'precomposeunicode|logallrefupdates|hookspath|symlinks)|receive\.denynonfastforwards|'
                             r'branch\.[\w./-]+\.(remote|merge)|remote\.origin\.(url|fetch)|user\.(name|email)', key),
                'Custom Git configuration. Use the terminal.')


def revision():
    head = git('rev-parse', '--verify', '--quiet', 'HEAD', optional=True)
    branch = git('symbolic-ref', '--quiet', '--short', 'HEAD', optional=True)
    remote = git('config', '--get', 'remote.origin.url', optional=True)
    return dict(head=head, branch=branch, remote=remote if REMOTE.fullmatch(remote) else '')


def commit_reviewed(path, data, msg):
    # Use the Git index lock to serialize with ordinary Git writers. Build the
    # commit from HEAD and an exact object, leaving unrelated staging intact.
    repo = Path.cwd() / '.git'
    lock = repo / 'index.lock'
    index = repo / 'index'
    require(not any((repo / name).exists() for name in
                    ('MERGE_HEAD', 'CHERRY_PICK_HEAD', 'REVERT_HEAD', 'rebase-apply', 'rebase-merge')))
    with lock.open('xb') as output:
        replaced = False
        try:
            if os.path.lexists(index):
                info = index.lstat()
                require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= 8*1024*1024)
                os.fchmod(output.fileno(), info.st_mode & 0o660)
            require(not git('ls-files', '-u'), 'Resolve existing conflicts first')
            require(not git('diff', '--cached', '--name-only', '--no-renames', '--ita-visible-in-index',
                            '--no-ext-diff', '--no-textconv', '--', path), 'Review staged changes first')
            require(git('ls-files', '--cached', '--others', '--exclude-standard', '--', path) == path,
                    'Ignored or unsupported file')
            previous = revision()['head']
            require(not previous or index.exists())
            mode = '100755' if os.lstat(path).st_mode & 0o100 else '100644'
            oid = git('hash-object', '-w', '--no-filters', '--stdin', blob=data)
            entry = ('update-index', '--add', '--cacheinfo', mode, oid, path)
            with tempfile.TemporaryDirectory(dir=repo) as folder:
                scratch = Path(folder) / 'index'
                if previous:
                    git('read-tree', previous, index=scratch)
                git(*entry, index=scratch)
                tree = git('write-tree', index=scratch)
                if previous:
                    require(tree != git('rev-parse', previous + '^{tree}'), 'No changes')
                if index.exists():
                    scratch.write_bytes(index.read_bytes())
                    git(*entry, index=scratch)
                output.write(scratch.read_bytes())
                output.flush()
                os.fsync(output.fileno())
            parent = ['-p', previous] if previous else []
            require(contents(path) == data, 'File changed, read again')
            commit = git('commit-tree', tree, *parent, '-m', msg)
            git('update-ref', 'HEAD', commit, previous or '0'*40)
            os.replace(lock, index)
            replaced = True
        finally:
            if not replaced:
                lock.unlink(missing_ok=True)


@contextlib.contextmanager
def push_access(root, project, q):
    # Open this one private file before dropping privileges. Do not parse or
    # pass its contents to any process until the reviewed revision matches.
    if q['op'] != 'push' or q.get('confirm') is not True:
        yield None
        return
    folder = Path('/run/project-env') if root == ROOT else root / '.project-env'
    try:
        with directory(folder) as fd:
            parent = os.fstat(fd)
            require(parent.st_uid == os.geteuid() and not parent.st_mode & 0o077)
            stream = os.open(project, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
    except OSError:
        raise Refused('Load project push credentials in Studio') from None
    with os.fdopen(stream, 'rb') as private:
        info = os.fstat(stream)
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_size <= 8192
                and not info.st_mode & 0o077 and info.st_uid == os.geteuid())
        yield private


def authorization(stream, remote):
    values = project_env.parse(stream.read(8193).decode())
    token = values.get('EMOCIO_PUSH_TOKEN', '')
    require(values.get('EMOCIO_PUSH_ORIGIN') == remote and re.fullmatch(r'[A-Za-z0-9_-]{8,255}', token),
            'Check project push credentials and destination in Studio')
    return 'Authorization: Basic ' + base64.b64encode(('x-access-token:' + token).encode()).decode()


def git_action(q, credential):
    repository()
    op = q['op']
    if op in ('branch', 'push', 'commit'):
        require(q['confirm'] is True)
    if op in ('diff', 'commit'):
        path = q['path']
        data = contents(path)
    if op == 'diff' and data is not None and not git('ls-files', '--', path):
        require(len(data) <= 4096, 'Output too large. Review it in the terminal.')
        text = 'Untracked ' + path + '\n' + data.decode()
    elif op == 'diff':
        ref = ['HEAD'] if revision()['head'] else []
        text = git('diff', '--no-ext-diff', '--no-textconv', '--ignore-submodules=all', *ref, '--', path)
    elif op == 'status':
        text = git('status', '--short', '--ignore-submodules=all')
    elif op == 'branch':
        require(NAME.fullmatch(q['name']))
        git('switch', '-c', q['name'])
        text = 'Created branch'
    elif op == 'commit':
        msg = q['message']
        require(data is not None and 1 <= len(msg.strip()) <= 180 and msg.isprintable() and
                not project_sync.SECRET.search(msg))
        require(q.get('base') == digest(data), 'File changed, read again')
        commit_reviewed(path, data, msg)
        text = 'Committed ' + path
    elif op == 'push':
        current = revision()
        require(current['remote'] and current['head'] and NAME.fullmatch(current['branch'])
                and all(current[k] == q[k] for k in current), 'Review the current Git destination first')
        git('push', '--no-verify', '--recurse-submodules=no', '--', current['remote'],
            current['head'] + ':refs/heads/' + current['branch'],
            authorization=authorization(credential, current['remote']))
        text = 'Pushed reviewed commit'
    else:
        raise Refused('Unknown operation')
    return dict(text=text, **revision())


def job_command(kind, project):
    if kind == 'check':
        return [*PYTHON, SELF, '--check', project]
    return ['su', '-s', '/bin/sh', 'ac' + kind, '-c', 'exec /run/emocio/agent-session']


def save_record(folder, row):
    with tempfile.NamedTemporaryFile(dir=folder, delete=False, mode='w') as tmp:
        json.dump(row, tmp)
        tmp.flush()
        os.fsync(tmp.fileno())
    os.replace(tmp.name, folder / (row['id'] + '.json'))


def lease(path):
    fd = os.open(path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        os.close(fd)
        raise
    return fd


def worker(folder, job, command):
    # Only the worker holding the live lease may signal its own process group.
    row = json.loads((folder / (job + '.json')).read_text())
    stop = folder / (job + '.stop')
    row.update(state='failed', code=None)
    try:
        with subprocess.Popen(command, cwd='/', start_new_session=True, stdin=subprocess.DEVNULL,
                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as child:
            while child.poll() is None:
                if stop.exists():
                    with contextlib.suppress(ProcessLookupError):
                        os.killpg(child.pid, signal.SIGTERM)
                    try:
                        child.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        with contextlib.suppress(ProcessLookupError):
                            os.killpg(child.pid, signal.SIGKILL)
                    row.update(state='stopped', code=child.wait())
                    break
                time.sleep(.25)
            else:
                row.update(state='completed' if child.returncode == 0 else 'failed', code=child.returncode)
    finally:
        save_record(folder, row)


def history(folder):
    rows = []
    for record in folder.glob('*.json'):
        row = json.loads(record.read_text())
        if row['state'] == 'running':
            try:
                fd = lease(record.with_suffix('.lease'))
            except BlockingIOError:
                if record.with_suffix('.stop').exists():
                    row['state'] = 'stopping'
            else:
                os.close(fd)
                row = json.loads(record.read_text())
                if row['state'] == 'running':
                    row['state'] = 'interrupted'
                    save_record(folder, row)
        rows.append(row)
    return sorted(rows, key=lambda r: r['started'], reverse=True)


def jobs(q, project, root):
    state = root / '.desk'
    state.mkdir(mode=0o700, exist_ok=True)
    with directory(state, lock=True):
        folder = state / project
        folder.mkdir(mode=0o700, exist_ok=True)
        with directory(folder):
            rows = history(folder)
            active = [r for r in rows if r['state'] in ('running', 'stopping')]
            if q['op'] == 'jobs':
                health = 'No managed jobs running'
                if active:
                    health = ', '.join(r['kind'] + ' ' + r['state'] for r in active)
                if root == ROOT:
                    report = subprocess.run([*PYTHON, '/run/emocio/supervisor.py', 'health'], cwd='/',
                                            env=environment(), timeout=5, capture_output=True)
                    if not report.returncode:
                        health += '\n' + report.stdout.decode().strip()
                return dict(jobs=rows, health=health)
            require(q['confirm'] is True)
            if q['op'] == 'stop':
                item = next((r for r in active if r['id'] == q['job']), None)
                require(item is not None and item['state'] == 'running', 'No such running job')
                (folder / (item['id'] + '.stop')).touch(exist_ok=False)
                return dict(item, state='stopping')
            kind = q['kind']
            require(kind in ('check', 'codex', 'claude'))
            require(not any(r['id'] == q['id'] for r in rows), 'Request already used')
            require(not any(r['kind'] == kind for r in active), 'Already running')
            if len(rows) >= 32:
                old = next(r for r in reversed(rows) if r not in active)
                for ext in ('.json', '.stop', '.lease'):
                    (folder / (old['id'] + ext)).unlink(missing_ok=True)
            row = dict(id=q['id'], kind=kind, started=int(time.time()), state='running', code=None)
            env = environment()
            env.update(AC_MODE='supervise', AC_AGENT=kind, AC_NAME=project, TERM='xterm-256color')
            cmd = job_command(kind, project)
            python = PYTHON
            if root != ROOT:
                python = [sys.executable, '-I', '-S', '-B']
                if kind == 'check':
                    cmd = [*python, SELF, '--check-local', str(root / project)]
            fd = lease(folder / (row['id'] + '.lease'))
            try:
                save_record(folder, row)
                worker_process = subprocess.Popen(
                    [*python, SELF, '--worker', str(folder), row['id'], *cmd],
                    cwd='/', env=env, pass_fds=(fd,), start_new_session=True,
                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                WORKERS.append(worker_process)
            finally:
                os.close(fd)
            return row


def execute(q, root):
    op = q['op']
    require(isinstance(op, str))
    with os.fdopen(os.open(root / '.active', os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)) as f:
        project = f.read(66).rstrip('\n')
    require(NAME.fullmatch(project) and stat.S_ISDIR(os.lstat(root / project).st_mode), 'Select a project')
    require(op == 'list' or q.get('project') == project, 'Project changed, refresh')
    if op in ('jobs', 'start', 'stop'):
        return jobs(q, project, root)
    with push_access(root, project, q) as credential:
        if root == ROOT:
            drop_root()
        return work(q, project, root, credential)


def work(q, project, root, credential):
    op = q['op']
    # The command is a fresh process. Restore cwd for in-process fixture tests too.
    with directory('.') as original, directory(root / project, lock=True) as repo:
        os.fchdir(repo)
        try:
            if op == 'list':
                return dict(project=project, **file_list(number(q.get('offset', 0))))
            if op in ('read', 'write'):
                return file_action(q, project, Path('/run/acproject') if root == ROOT else root)
            return git_action(q, credential)
        finally:
            os.fchdir(original)


def respond(wire, root=ROOT):
    ident = ''
    try:
        require(len(wire) <= 3072)
        q = json.loads(decode(wire))
        require(isinstance(q, dict) and ID.fullmatch(q['id']))
        ident = q['id']
        data = execute(q, root)
        require(len(json.dumps(data, ensure_ascii=False).encode()) <= 12000, 'Result too large')
        return dict(id=ident, ok=True, data=data)
    except Refused as error:
        return dict(id=ident, ok=False, error=str(error))
    except (ValueError, TypeError, KeyError, OSError, subprocess.SubprocessError, RecursionError):
        return dict(id=ident, ok=False, error='Operation unavailable, invalid input or restricted file')


if __name__ == '__main__':
    if len(sys.argv) >= 5 and sys.argv[1] == '--worker':
        worker(Path(sys.argv[2]), sys.argv[3], sys.argv[4:])
    elif len(sys.argv) == 3 and sys.argv[1] in ('--check', '--check-local'):
        # Stop targets this process group, including all Git checks.
        CHECK_PROCESS = True
        if sys.argv[1] == '--check':
            drop_root()
            os.chdir(ROOT / sys.argv[2])
        else:
            os.chdir(sys.argv[2])
        repository()
        git('fsck', '--connectivity-only', '--no-dangling')
    else:
        wire = sys.stdin.buffer.read(3073).decode('ascii', 'replace') if sys.argv[1:] == ['--stdin'] else ''
        result = respond(wire)
        print('EMOCIO-DESK:' + encode(json.dumps(result, separators=(',', ':'), ensure_ascii=False).encode()))
