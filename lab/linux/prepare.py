"""Prepare the local lab from SHA-256-pinned Alpine and Codex archives on macOS."""
import hashlib
import json
import tarfile
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ALPINE = "https://dl-cdn.alpinelinux.org/alpine/v3.22/"
NPM = "https://registry.npmjs.org/@openai/codex/-/"
CLI = "package/vendor/aarch64-unknown-linux-musl/bin/codex"


def download(url, dest):
    subprocess.run(["curl", "-q", "-fsS", "--retry", "2", "--connect-timeout", "20",
                    "--max-time", "300", "-o", dest, url], check=True)


def verify(path, expected):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    if digest.hexdigest() != expected:
        raise ValueError(f"SHA-256 mismatch for {path.name}")


def cache(path, url, expected):
    if path.exists():
        verify(path, expected)
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        part = Path(tmp) / path.name
        download(url, part)
        verify(part, expected)
        part.rename(path)


def extract_cli(archive, root):
    """Unpack the pinned platform payload with its native helpers and manifest."""
    prefix = CLI.removesuffix("bin/codex")
    with tarfile.open(archive, "r|gz") as package:
        for item in package:
            if not item.name.startswith(prefix) or item.isdir():
                continue
            name = item.name[len(prefix):]
            if not item.isfile() or any(p in ("", ".", "..") for p in name.split("/")):
                raise ValueError("Unsafe Codex archive member")
            target = root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            with package.extractfile(item) as source, target.open("xb") as out:
                shutil.copyfileobj(source, out, 1024 * 1024)
            target.chmod(0o755 if item.mode & 0o111 else 0o644)
    for name in ("codex-package.json", "bin/codex", "bin/codex-code-mode-host",
                 "codex-path/rg", "codex-resources/bwrap"):
        path = root / name
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Incomplete Codex package: {name}")
        if name != "codex-package.json":
            path.chmod(0o755)
    meta = json.loads((root / "codex-package.json").read_bytes())
    if (meta.get("layoutVersion") != 1 or meta.get("entrypoint") != "bin/codex"
            or meta.get("target") != "aarch64-unknown-linux-musl"
            or archive.name != f"codex-{meta.get('version')}-linux-arm64.tgz"):
        raise ValueError("Codex package does not match lock")


def prepare(work, lock):
    # The lock preserves both original extraction orders. Shared packages appear once.
    packages = {"q": [], "g": []}
    cli = None
    for line in lock.read_text().splitlines():
        group, digest, name = line.split()
        if group == "cli" and cli is None and re.fullmatch(r"codex-[0-9.]+-linux-arm64\.tgz", name):
            cli = work / "codex-download" / name
            cache(cli, NPM + name, digest)
        elif group in ("q", "g", "qg") and re.fullmatch(
                r"(main|community)/aarch64/[a-zA-Z0-9_+.\-]+\.apk", name):
            apk = work / "mirror" / name
            cache(apk, ALPINE + name, digest)
            for key in group:
                packages[key].append(apk)
        else:
            raise ValueError(f"Invalid package entry: {line}")
    if cli is None or not all(packages.values()):
        raise ValueError("Incomplete lab package lock")

    # Rebuild from empty directories only after verifying every cached archive.
    env = dict(os.environ, COPYFILE_DISABLE="1")
    with tempfile.TemporaryDirectory(dir=work) as tmp:
        stage = Path(tmp)
        for group, folder in (("q", "q"), ("g", "guest")):
            root = stage / folder
            root.mkdir()
            for apk in packages[group]:
                # APK modes belong to the guest. A private host umask would make
                # Git and the Python stdlib root-only after the project user switch.
                subprocess.run(["tar", "-xf", apk, "-C", root], env=env, check=True,
                               umask=0o022 if group == "g" else -1)
        for directory in ("opt", "usr/local/bin", "dev", "proc", "sys", "tmp"):
            (stage / "guest" / directory).mkdir(parents=True, exist_ok=True)
        extract_cli(cli, stage / "guest/opt/codex-package")
        cli_root = stage / "guest/opt/codex-package"
        for folder in (cli_root, *cli_root.rglob("*")):
            if folder.is_dir():
                folder.chmod(0o755)
        (stage / "codex").symlink_to("guest/opt/codex-package/bin/codex")
        subprocess.run(["tar", "-cf", "q.tar", "-C", "q", "lib", "usr/lib",
                        "usr/bin/qemu-system-aarch64"], cwd=stage, env=env, check=True)
        for name in ("q", "guest", "codex", "q.tar"):
            dest = work / name
            if dest.is_dir():
                shutil.rmtree(dest)
            (stage / name).replace(dest)


if __name__ == "__main__":
    prepare(HERE.parents[1] / "build/linux", HERE / "packages.lock")
