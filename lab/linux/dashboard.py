"""Explicit, read-only reports for the paired lab browser. No network listener."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import sys
import time

# The guest invokes us with -I -S. Only use the packaged sibling, never the project.
if __name__ == '__main__':
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import project_sync

PROC = Path('/proc')


def overview():
    free = next(line.split()[1] for line in (PROC / 'meminfo').read_text().splitlines()
                if line.startswith('MemAvailable:'))
    return dict(project=Path.cwd().name, freeMiB=int(free) // 1024,
                diskMiB=shutil.disk_usage('.').free // (1024 ** 2),
                uptime=int(float((PROC / 'uptime').read_text().split()[0])))


def ticks():
    deadline = time.monotonic() + 900
    while time.monotonic() < deadline:
        yield
        time.sleep(3)


def preview(files, steps):
    if not (1 <= len(files) <= 2 and files[0].endswith('.html')
            and (len(files) == 1 or files[1].endswith('.css'))):
        raise ValueError()
    previous = None
    for _ in steps:
        # Recheck names, links, size and contents every time. Fail closed on deletion.
        current = {name: project_sync.selected(name) for name in files}
        if None in current.values() or sum(len(b) for b in current.values()) > 262144:
            raise ValueError()
        wire = project_sync.encode(current)
        digest = hashlib.sha256(wire).hexdigest()
        if digest != previous:
            print('\x1b]7717;' + digest + ';' + wire.decode('ascii') + '\x07', flush=True)
            previous = digest


def main():
    commands = argparse.ArgumentParser()
    modes = commands.add_subparsers(dest='mode', required=True)
    modes.add_parser('overview')
    watch = modes.add_parser('preview')
    watch.add_argument('files', nargs='+')
    watch.add_argument('--confirm', action='store_true', required=True)
    args = commands.parse_args()
    if args.mode == 'overview':
        data = overview()
        print('Linux •', data['project'], '•', data['freeMiB'], 'MiB available RAM •',
              data['diskMiB'], 'MiB free disk')
        print('\x1b]7719;' + json.dumps(data, separators=(',', ':')) + '\x07', flush=True)
    else:
        print('Watching selected files for 15 minutes. Open Preview in the lab browser. Ctrl+C stops sharing.')
        preview(args.files, ticks())


if __name__ == '__main__':
    try:
        main()
    except KeyboardInterrupt:
        print('Preview stopped.')
    except (OSError, ValueError, StopIteration):
        sys.exit('Report unavailable. For preview select one safe HTML and optionally one CSS file within 256 KiB.')
