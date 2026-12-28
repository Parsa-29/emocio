"""Serve one signed Emocio feed on the host loopback for the Android emulator."""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import threading


FILES = {'catalog.txt', 'catalog.sig', 'Image.acimg', 'initrd.acimg', 'linux.ext4.acimg',
         'workspace.ext4.acimg', 'terminal.ext4.acimg'}
BREAK_AT = 4 * 1024 * 1024


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        # Default handler includes arbitrary request text. Log only known fields below.
        pass

    def do_HEAD(self):
        self.serve_file(head=True)

    def do_GET(self):
        self.serve_file(head=False)

    def serve_file(self, head):
        name = self.path[1:]
        leaf = re.sub(r'^[0-9a-f]{64}\.', '', name)
        if not self.path.startswith('/') or leaf not in FILES or (name != leaf) != leaf.endswith('.acimg'):
            return self.send_error(404)
        file = self.server.root / name
        if file.is_symlink() or not file.is_file():
            return self.send_error(404)

        size = file.stat().st_size
        start, end = 0, size - 1
        ranges = self.headers.get_all('Range', [])
        if ranges:
            match = re.fullmatch(r'bytes=([0-9]{1,19})-([0-9]{0,19})', ranges[0])
            if match:
                start = int(match[1])
                if match[2]:
                    end = min(end, int(match[2]))
            if not match or len(ranges) != 1 or start > end:
                self.send_response(416)
                self.send_header('Content-Range', f'bytes */{size}')
                self.send_header('Content-Length', '0')
                self.end_headers()
                return

        status = 206 if ranges else 200
        self.send_response(status)
        self.send_header('Accept-Ranges', 'bytes')
        self.send_header('Content-Type', 'application/octet-stream')
        self.send_header('Cache-Control', 'no-store')
        if ranges:
            self.send_header('Content-Range', f'bytes {start}-{end}/{size}')
        remaining = end - start + 1
        self.send_header('Content-Length', str(remaining))
        self.end_headers()
        if head:
            return

        if leaf == 'linux.ext4.acimg' and start == 0 and remaining > BREAK_AT:
            with self.server.lock:
                if self.server.interrupt_once:
                    self.server.interrupt_once = False
                    self.close_connection = True
                    remaining = BREAK_AT
        print(f'{status} {leaf} offset={start} sending={remaining}', flush=True)
        with file.open('rb') as stream:
            stream.seek(start)
            while remaining:
                chunk = stream.read(min(remaining, 128 * 1024))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)


class Server(ThreadingHTTPServer):
    def __init__(self, root, interrupt_once=False, port=18791):
        self.root = root
        self.interrupt_once = interrupt_once
        self.lock = threading.Lock()
        super().__init__(('127.0.0.1', port), Handler)

    def handle_error(self, request, client_address):
        print('Request interrupted', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('feed', type=Path)
    parser.add_argument('--interrupt-once', action='store_true')
    args = parser.parse_args()
    expected = {'catalog.txt', 'catalog.sig'}
    catalog = args.feed / 'catalog.txt'
    if catalog.is_symlink() or not catalog.is_file() or catalog.stat().st_size > 4096:
        parser.error('Missing catalog')
    rows = [line.split() for line in catalog.read_text().splitlines()[1:]]
    if (len(rows) != 5 or any(len(row) != 6 or not re.fullmatch('[0-9a-f]{64}', row[4]) for row in rows)
            or {row[0] + '.acimg' for row in rows} != FILES - expected):
        parser.error('Invalid image list')
    expected.update(row[4] + '.' + row[0] + '.acimg' for row in rows)
    if any((args.feed / f).is_symlink() or not (args.feed / f).is_file() for f in expected):
        parser.error('Missing signed feed or invalid file type')
    with Server(args.feed, args.interrupt_once) as server:
        print('Listening on http://127.0.0.1:18791/', flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == '__main__':
    main()
