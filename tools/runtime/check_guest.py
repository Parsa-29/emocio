"""Ensure the verified feed actually ships this checkout's guest monitor."""
import gzip
import hashlib
from pathlib import Path
import re
import sys


def check_guest(feed, source):
    rows = (feed / 'catalog.txt').read_text(encoding='ascii').splitlines()
    [row] = [line for line in rows if line.startswith('initrd ')]
    _, length, sha, size, digest, _ = row.split(' ')
    if not re.fullmatch('[0-9a-f]{64}', digest) or not 0 < int(length) <= 32 * 1024**2:
        raise ValueError('Invalid initrd metadata')
    image = feed / (digest + '.initrd.acimg')
    if image.stat().st_size != int(size) or hashlib.sha256(image.read_bytes()).hexdigest() != digest:
        raise ValueError('Invalid packed initrd')
    with gzip.open(image, 'rb') as stream:
        data = stream.read(int(length) + 1)
    if len(data) != int(length) or hashlib.sha256(data).hexdigest() != sha:
        raise ValueError('Invalid initrd')

    # Read the newc payload in memory. Never extract paths or execute the guest.
    pos = 0
    sources = {'terminal.py':source}
    if rows[0] in ('emocio-1 6', 'emocio-1 7'):
        for name in ('terminal.sh','desk.py','project_env.py','portable.py','emocio',
                     'project-user.py','project_sync.py','supervisor.py'):
            sources[name] = source.parent / name
        sources['harness.py'] = source.parents[2] / 'tools/harness/migrate.py'
    if rows[0] == 'emocio-1 7':
        sources['container_check.py'] = source.parent / 'container_check.py'
    matches = {name:[] for name in sources}
    while True:
        header = data[pos:pos+110]
        if len(header) != 110 or header[:6] != b'070701':
            raise ValueError('Invalid newc archive')
        name_size = int(header[94:102], 16)
        file_size = int(header[54:62], 16)
        pos += 110
        name = data[pos:pos+name_size]
        start = (pos + name_size + 3) & ~3
        if not name.endswith(b'\0') or start + file_size > len(data):
            raise ValueError('Truncated newc archive')
        if name == b'TRAILER!!!\0':
            break
        key = name[:-1].decode('utf-8')
        if key in matches:
            matches[key].append(data[start:start+file_size])
        pos = (start + file_size + 3) & ~3
    for name, path in sources.items():
        if matches[name] != [path.read_bytes()]:
            raise ValueError(f'Stale or missing {name} in runtime, rebuild before signing')


if __name__ == '__main__':
    check_guest(Path(sys.argv[1]), Path(__file__).resolve().parents[2] / 'lab/linux/terminal.py')
    print('Guest monitor and required helpers match this checkout')
