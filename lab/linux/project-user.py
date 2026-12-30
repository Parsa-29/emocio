"""Drop root and the interactive environment before working on shared repos."""
import os
import pwd
import sys

account = pwd.getpwnam("acproject")
if not account.pw_uid or not account.pw_gid:
    sys.exit("Invalid project account")
os.setgroups([])
os.setgid(account.pw_gid)
os.setuid(account.pw_uid)
os.umask(0o007)
environment = {key: os.environ[key] for key in (
    "HTTPS_PROXY", "HTTP_PROXY", "https_proxy", "http_proxy", "NO_PROXY", "no_proxy"
) if key in os.environ}
environment.update(PATH="/run/emocio:/usr/local/bin:/usr/bin:/bin",
                   HOME=account.pw_dir, GIT_TERMINAL_PROMPT="0", GIT_PAGER="cat",
                   GIT_CONFIG_GLOBAL="/dev/null", GIT_CONFIG_NOSYSTEM="1")
if (sys.argv[1:5] == ["python3", "-I", "-S", "-B"]
        and sys.argv[5:6] in (["/run/emocio/harness.py"], ["/run/emocio/portable.py"])):
    environment["EMOCIO_SHARED_PROJECT"] = "1"
os.execvpe(sys.argv[1], sys.argv[1:], environment)
