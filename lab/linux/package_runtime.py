"""Build an offline debug payload from the same pinned inputs as the ADB lab."""
import gzip
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import image
import prepare

HERE = Path(__file__).resolve().parent
OUT = image.WORK.parent / 'one-tap'


def pack(source, folder):
    digest = hashlib.sha256()
    with source.open('rb') as src, gzip.open(folder / (source.name + '.acimg'), 'wb', compresslevel=1) as dest:
        for chunk in iter(lambda: src.read(1024 * 1024), b''):
            digest.update(chunk)
            dest.write(chunk)
    return f"{source.name} {source.stat().st_size} {digest.hexdigest()}"


def select_libs(available, required, dependencies):
    pending, result = list(required), {}
    while pending:
        name = pending.pop()
        if name in result:
            continue
        if name not in available:
            raise ValueError(f"Missing QEMU library {name}")
        path = available[name].resolve(strict=True)
        result[name] = path
        pending.extend(dependencies(path))
    return result


def native_files(folder, assets):
    sdk = Path(os.getenv('ANDROID_HOME', Path.home() / 'Library/Android/sdk'))
    tools = sdk / 'ndk/27.1.12297006/toolchains/llvm/prebuilt/darwin-x86_64/bin'
    subprocess.run([tools / 'aarch64-linux-android26-clang', '-O2', '-fPIE', '-pie',
                    '-o', folder / 'liblaunch.so', HERE / 'launch.c'], check=True)

    def dependencies(path):
        info = subprocess.check_output([tools / 'llvm-readelf', '-d', path], text=True)
        return re.findall(r'\(NEEDED\).*?\[(.+?)\]', info)

    root = image.WORK / 'q'
    qemu = root / 'usr/bin/qemu-system-aarch64'
    loader = root / 'lib/ld-musl-aarch64.so.1'
    shutil.copyfile(qemu, folder / 'libqemu.so')
    shutil.copyfile(loader, folder / 'libloader.so')
    available = {p.name: p for lib in ('lib', 'usr/lib') for p in (root / lib).glob('*.so*')}
    libraries = select_libs(available, dependencies(qemu), dependencies)
    # Android extracts lib*.so only. Map versioned sonames to the packaged read-only code.
    mapped = {loader.resolve(): 'libloader.so'}
    lines = []
    for name, path in sorted(libraries.items()):
        if root not in path.parents:
            raise ValueError(f"Unexpected library path {path}")
        if path not in mapped:
            mapped[path] = f'libac{len(mapped)}.so'
            shutil.copyfile(path, folder / mapped[path])
        lines.append(f"{name} {mapped[path]}")
    (assets / 'libraries.txt').write_text('\n'.join(lines) + '\n')


def build():
    lock = HERE / 'packages.lock'
    if '--offline' in sys.argv:
        for line in lock.read_text().splitlines():
            group, _, name = line.split()
            cached = image.WORK / ('codex-download' if group == 'cli' else 'mirror') / name
            if not cached.is_file():
                raise FileNotFoundError(f"Missing offline package {name}")
    prepare.prepare(image.WORK, lock)
    image.image(session=True)
    image.workspace_seed(image.WORK / 'workspace.ext4')
    with tempfile.TemporaryDirectory(dir=image.WORK) as tmp:
        image.initrd(Path(tmp), session=True)
    with tempfile.TemporaryDirectory(dir=OUT.parent) as tmp:
        stage = Path(tmp) / 'runtime'
        assets, native = stage / 'assets/runtime', stage / 'jniLibs/arm64-v8a'
        for path in (assets, native):
            path.mkdir(parents=True)
        native_files(native, assets)
        rows = [pack(image.WORK / name, assets)
                for name in ('Image', 'initrd', 'linux.ext4', 'workspace.ext4')]
        (assets / 'manifest.txt').write_text('\n'.join(rows) + '\n')
        if OUT.exists():
            shutil.rmtree(OUT)
        stage.rename(OUT)


if __name__ == '__main__':
    build()
