"""Private per-project dotenv values. Plaintext lives only on Linux /run (tmpfs)."""
import os
import pwd
import re
import sys
import tempfile
from pathlib import Path

KEY = re.compile(r'[A-Z][A-Z0-9_]{0,63}')
BLOCKED = re.compile(r'^(?:LD_|GIT_|PYTHON|NODE_|BASH|ENV$|SHELL$|USER$|HOME$|PATH$|IFS$|CDPATH$|TMP|PROXY|.*_PROXY$|LC_|LANG|XDG_|SSL_|GCONV_|PERL|RUBY|DYLD_|NPM_|SSH_|PWD$|TZ$)')

def parse(text):
    values = {}
    for line in text.split('\n'):
        key, sep, value = line.partition('=')
        if (not sep or not KEY.fullmatch(key) or BLOCKED.match(key) or key in values
                or len(values) >= 64 or not value.isprintable()):
            raise ValueError()
        values[key] = value
    return values

def change(root, payload):
    if len(payload) > 8192:
        raise ValueError()
    project, sep, text = payload.decode().partition('\n')
    if not sep or not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}',project):
        raise ValueError()
    root.mkdir(mode=0o700, exist_ok=True)
    if root.is_symlink() or root.stat().st_uid != os.geteuid():
        raise ValueError()
    target = root / project
    if not text:
        target.unlink(missing_ok=True)
        return
    parse(text)
    with tempfile.NamedTemporaryFile(dir=root, delete=False) as tmp:
        tmp.write(text.encode())
    try:
        os.replace(tmp.name, target)
    finally:
        Path(tmp.name).unlink(missing_ok=True)

def command_values(values):
    return {key:value for key,value in values.items() if key not in ('EMOCIO_PUSH_TOKEN','EMOCIO_PUSH_ORIGIN')}

def read(root, project):
    return parse((root / project).read_text())

if __name__ == '__main__':
    try:
        project = sys.argv[1]
        if (not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}',project)
                or os.getcwd() != '/projects/' + project or len(sys.argv) < 3):
            raise ValueError()
        values = command_values(read(Path('/run/project-env'),project))
        user = pwd.getpwnam('acproject')
        if not user.pw_uid or not user.pw_gid:
            raise ValueError()
        os.setgroups([])
        os.setgid(user.pw_gid)
        os.setuid(user.pw_uid)
        os.umask(0o007)
        env = {k:v for k,v in os.environ.items() if k.lower() in ('http_proxy','https_proxy','no_proxy')}
        env.update(PATH='/run/emocio:/usr/local/bin:/usr/bin:/bin',HOME=user.pw_dir)
        os.execvpe(sys.argv[2],sys.argv[2:],{**env,**values})
    except (OSError,ValueError,KeyError,IndexError):
        sys.exit('Open Studio and load project variables before using with-env.')
