"""Bounded, opt-in foreground transport recovery. No prompts or PTY input recorded."""
import fcntl
import os
from pathlib import Path
import signal
import subprocess
import sys
import time

COMMANDS = {
    "claude": (["claude", "auth", "status"], ["claude", "remote-control"]),
    "codex": (["codex", "login", "status"], ["codex", "remote-control", "--no-daemon"]),
}


def acquire(directory):
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        os.close(fd)
        return None
    return fd


def health():
    for agent in COMMANDS:
        home = Path("/run/ac" + agent)
        fd = acquire(home)
        if fd is None:
            state = "foreground or pairing active"
        else:
            os.close(fd)
            state = "daemon requested" if agent == "codex" and (home/".managed").exists() else "no managed transport"
        print(agent, state)


def supervise(agent, home, once=False):
    check, command = COMMANDS[agent]
    lock = acquire(home)
    if lock is None:
        print("Remote service already running or pairing")
        return 1
    try:
        for delay in (0, 3, 10):
            if delay:
                print(f"Transport exited. Retrying in {delay}s. Ctrl+C to cancel.", flush=True)
                time.sleep(delay)
            if agent == "codex" and (home/".managed").exists():
                print("Daemon active. Use emocio unpair codex before switching modes.")
                return 1
            if once:
                # agent-session has checked login. Preserve direct CLI signal behaviour.
                os.set_inheritable(lock, True)
                os.execvp(command[0], command)
            status = subprocess.run(check, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                    stderr=subprocess.DEVNULL, timeout=30)
            if status.returncode:
                print("Check account with emocio login", agent)
                return 1
            print(f"Supervising {agent} in {Path.cwd().name}. Ctrl+C to stop.", flush=True)
            # Keep the native TTY. Pass the lease to the child if the monitor is killed.
            child = subprocess.Popen(command, pass_fds=(lock,))
            try:
                code = child.wait()
            finally:
                if child.poll() is None:
                    child.terminate()
                    try:
                        child.wait(timeout=3)
                    except subprocess.TimeoutExpired:
                        child.kill()
                        child.wait()
            if code in (0, 129, 130, 143, -signal.SIGHUP, -signal.SIGINT, -signal.SIGTERM):
                return code if code >= 0 else 128 - code
        print("Restart limit reached. Check emocio health and login before restarting.")
        return 1
    finally:
        os.close(lock)


def cancel(*_):
    raise KeyboardInterrupt()


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["health"]:
            health()
        else:
            for sig in (signal.SIGHUP, signal.SIGTERM):
                signal.signal(sig, cancel)
            sys.exit(supervise(os.environ["AC_AGENT"], Path.home(), sys.argv[1:] == ["once"]))
    except KeyboardInterrupt:
        sys.exit(130)
    except (KeyError, OSError, subprocess.TimeoutExpired):
        sys.exit("Supervisor unavailable. Check installation and account status.")
