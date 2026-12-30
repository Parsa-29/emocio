"""Assemble an offline ARM64 disk and a tiny initramfs from verified Alpine packages."""
import gzip
import os
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
WORK = HERE.parents[1] / 'build/linux'
ROOT = WORK / 'guest'


def filesystem_env():
    sdk = Path(os.getenv("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    env = os.environ.copy()
    conf = sdk / 'platform-tools/mke2fs.conf'
    if conf.exists():
        env['MKE2FS_CONFIG'] = str(conf)
    return env


def workspace_seed(target):
    # Build an empty, journaled data volume separately from the disposable guest OS.
    target.write_bytes(b'')
    subprocess.run(['mke2fs', '-q', '-t', 'ext4', '-j', '-F', '-m', '0', '-b', '4096', '-I', '256',
                    str(target), '128M'], env=filesystem_env(), check=True)


def install_session_files(scripts, opt):
    if any((opt / name).exists() for name in ('shipping.py', 'verify.py')):
        raise ValueError("Refusing to reuse developer lab files in the app guest")
    shutil.copyfile(scripts / 'codex_check.py', opt / 'codex_protocol.py')
    for name in ('agent.py', 'tunnel.py', 'workspace.py', 'projects.py', 'live_task.py', 'github_repo.py'):
        shutil.copyfile(scripts / name, opt / name)
    shutil.copyfile(scripts.parent / 'checkout/shipping.py', opt / 'fixture.py')


def image(session=False):
    # Alpine ARM64 wraps a gzipped Linux Image in an EFI zboot header.
    kernel = (ROOT / 'boot/vmlinuz-virt').read_bytes()
    if kernel[4:8] == b'zimg':
        start, length = struct.unpack_from('<II', kernel, 8)
        kernel = gzip.decompress(kernel[start:start + length])
    if kernel[56:60] != b'ARMd':
        raise ValueError("unexpected ARM64 Image header")
    (WORK / 'Image').write_bytes(kernel)
    # Local single-purpose OCI rootfs. The checks and candidate are mounted read-only.
    with tarfile.open(ROOT / 'opt/python.tar', 'w', format=tarfile.GNU_FORMAT) as archive:
        for name in ('lib/ld-musl-aarch64.so.1', 'lib/libc.musl-aarch64.so.1',
                     'usr/bin/python3.12', 'usr/lib/libpython3.12.so.1.0',
                     'usr/lib/python3.12/encodings', 'usr/lib/python3.12/os.py',
                     'etc/passwd', 'etc/group', 'tmp', 'dev', 'proc', 'sys'):
            archive.add(ROOT / name, arcname=name)
        libdir = 'usr/lib/python3.12/lib-dynload'
        archive.add(ROOT / libdir, arcname=libdir, recursive=False)
        for so in (ROOT / 'usr/lib').glob('libz.so*'):
            archive.add(so, arcname='usr/lib/' + so.name)
    # Preserve the package layout for native daemon discovery without duplicating binaries.
    for name, relative in (('codex', 'bin/codex'), ('rg', 'codex-path/rg'), ('bwrap', 'codex-resources/bwrap')):
        link = ROOT / 'usr/local/bin' / name
        if not link.is_symlink():
            link.symlink_to('../../../opt/codex-package/' + relative)
    if session:
        install_session_files(HERE, ROOT / 'opt')
    else:
        for name in ('checkout/shipping.py', 'control/verify.py'):
            shutil.copyfile(HERE.parent / name, ROOT / 'opt' / Path(name).name)
    (ROOT / 'etc/os-release').write_text('NAME="Alpine Linux"\nID=alpine\nVERSION_ID=3.22\n')
    target = WORK / 'linux.ext4'
    target.write_bytes(b'')
    subprocess.run(['mke2fs', '-q', '-t', 'ext4', '-F', '-m', '0', '-b', '4096', '-d',
                    str(ROOT), str(target), '1280M'], env=filesystem_env(), check=True)


def initrd(boot, session=False):
    for name in ('bin', 'dev', 'sys', 'proc', 'newroot'):
        (boot / name).mkdir(exist_ok=True)
    shutil.copy(ROOT / 'bin/busybox.static', boot / 'bin/busybox')
    (boot / 'bin/sh').symlink_to('busybox')
    mods = next((ROOT / 'lib/modules').iterdir())
    for name in ('virtio_mmio', 'virtio_blk', 'crc32c_generic', 'crc16', 'mbcache', 'jbd2', 'ext4'):
        mod = next(mods.rglob(name + '.ko.gz'))
        (boot / (name + '.ko')).write_bytes(gzip.decompress(mod.read_bytes()))
    scripts = {'probe.sh': 'session.sh', 'codex_check.py': 'session.py'} if session else {}
    if session:
        for name in ('terminal.py', 'desk.py', 'project_env.py', 'portable.py', 'claude_sync.py', 'terminal.sh', 'setup-claude', 'emocio', 'agent-session', 'project-user.py', 'project_sync.py', 'supervisor.py', 'devtools.py', 'dashboard.py', 'container_check.py'):
            shutil.copyfile(HERE / name, boot / name)
        shutil.copyfile(HERE.parents[1] / 'tools/harness/migrate.py', boot / 'harness.py')
        shutil.copyfile(HERE.parents[1] / 'tools/emocio-mcp/mcp.py', boot / 'mcp.py')
        (boot / 'app-session').touch()
    for f in ('init', 'probe.sh', 'codex_check.py'):
        shutil.copyfile(HERE / scripts.get(f, f), boot / f)
        (boot / f).chmod(0o755)
    listing = '\n'.join(str(p.relative_to(boot)) for p in sorted(boot.rglob('*'))) + '\n'
    with (WORK / 'initrd').open('wb') as dest:
        subprocess.run(['cpio', '-o', '-H', 'newc'], cwd=boot, input=listing.encode(), stdout=dest, check=True)


if __name__ == '__main__':
    if '--initrd-only' not in sys.argv:
        image()
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        initrd(Path(tmp))
