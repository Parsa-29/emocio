"""Bounded wire format shared by the guest snapshot command and Mac migration CLI."""
import argparse
import base64
import hashlib
import json
import os
import re
import stat
import sys

# Uploads are binary frames. Return snapshots remain small PTY records.
UPLOAD_FILES = 2048
UPLOAD_BYTES = 8 * 1024 * 1024
UPLOAD_FILE_BYTES = 1024 * 1024
UPLOAD_WIRE = 12 * 1024 * 1024

EXCLUDED = set(("node_modules venv vendor __pycache__ target build dist cache caches coverage "
                "deriveddata pods env auth auth.json cookies cookies.sqlite logins.json chrome "
                "chromium firefox profiles browser default sessions").split())
SENSITIVE = re.compile(
    r"(?i)(^|[._-])(dotenv|env|auth|cookies?|credentials?|secrets?|passwords?|tokens?|id_(rsa|dsa|ecdsa|ed25519)|"
    r"google-services|service[-_]?account|api[-_]?keys?)([._-]|$)|"
    r"\.(pem|key|pfx|p12|p8|keystore|jks|kdbx|der|o|a|dylib|so|dll|exe|node|pyc|class|jar|apk|wasm|app|bin|zip|gz)$")
SECRET = re.compile(
    r"(?i)-----BEGIN [^\n]*PRIVATE KEY|\bBearer\s+\S+|(?:sk-|gh[pousr]_|github_pat_|AKIA)\S{8,}|"
    r"""(?:token|secret|password|cookie|authorization|api[_-]?key)['"]?\s*[:=]\s*\S|"""
    r"://[^/\s]+@|[?&](?:key|signature|token)=")


def validate(path, data):
    if (len(path) > 180 or SECRET.search(path) or any(
            not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.-]*', p) or p.endswith('.')
            or p.lower() in EXCLUDED or SENSITIVE.search(p) for p in path.split('/'))):
        raise ValueError()
    if data is not None and (b'\0' in data or data.startswith((b'MZ', b'\x7fELF'))
                             or SECRET.search(data.decode('utf8'))):
        raise ValueError()


def encode(files, *, upload=False):
    count, size = (UPLOAD_FILES, UPLOAD_BYTES) if upload else (64, 262144)
    if not 1 <= len(files) <= count or sum(len(v or b'') for v in files.values()) > size:
        raise ValueError()
    rows = []
    for path, data in sorted(files.items()):
        if upload and (data is None or len(data) > UPLOAD_FILE_BYTES):
            raise ValueError()
        validate(path, data)
        rows.append([path, None if data is None else base64.b64encode(data).decode()])
    return json.dumps(rows, separators=(',', ':')).encode()


def selected(path):
    validate(path, None)
    flags = os.O_RDONLY | os.O_NOFOLLOW
    directory = os.open('.', flags | os.O_DIRECTORY)
    try:
        *folders, name = path.split('/')
        for folder in folders:
            child = os.open(folder, flags | os.O_DIRECTORY, dir_fd=directory)
            os.close(directory)
            directory = child
        with os.fdopen(os.open(name, flags | os.O_NONBLOCK, dir_fd=directory), 'rb') as stream:
            info = os.fstat(stream.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > 262144:
                raise ValueError()
            data = stream.read(262145)
            if len(data) != info.st_size:
                raise ValueError()
            return data
    except FileNotFoundError:
        return None
    finally:
        os.close(directory)


def main():
    parser = argparse.ArgumentParser(description='Review selected project files for the loopback browser.')
    parser.add_argument('paths', nargs='+')
    parser.add_argument('--confirm', action='store_true')
    args = parser.parse_args()
    if not 1 <= len(args.paths) <= 64 or len(set(p.lower() for p in args.paths)) != len(args.paths):
        raise ValueError()
    files = {p: selected(p) for p in args.paths}
    wire = encode(files)
    pin = hashlib.sha256(wire).hexdigest()
    for path, data in sorted(files.items()):
        print(path, 'missing' if data is None else hashlib.sha256(data).hexdigest())
    print('Snapshot SHA-256', pin)
    if args.confirm:
        # xterm consumes this as inert data. Never send any file bytes to stdin.
        print('\x1b]7717;' + pin + ';' + wire.decode('ascii') + '\x07', flush=True)
    else:
        print('Check each path and hash. Repeat with --confirm to send to the attached terminal.')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError):
        sys.exit('Snapshot refused. Choose up to 64 safe text files within 256 KiB.')
