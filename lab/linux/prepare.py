"""Prepare the local lab from SHA-256-pinned Alpine and Codex archives on macOS."""
import hashlib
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
                subprocess.run(["tar", "-xf", apk, "-C", root], env=env, check=True)
        for directory in ("opt", "usr/local/bin", "dev", "proc", "sys", "tmp"):
            (stage / "guest" / directory).mkdir(parents=True, exist_ok=True)
        with (stage / "codex").open("wb") as out:
            subprocess.run(["tar", "-xOf", cli, CLI], env=env, stdout=out, check=True)
        (stage / "codex").chmod(0o755)
        subprocess.run(["tar", "-cf", "q.tar", "-C", "q", "lib", "usr/lib",
                        "usr/bin/qemu-system-aarch64"], cwd=stage, env=env, check=True)
        for name in ("q", "guest", "codex", "q.tar"):
            dest = work / name
            if dest.is_dir():
                shutil.rmtree(dest)
            (stage / name).replace(dest)


if __name__ == "__main__":
    prepare(HERE.parents[1] / "build/linux", HERE / "packages.lock")
