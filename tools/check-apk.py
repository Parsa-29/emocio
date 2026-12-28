"""Validate a built Emocio APK offline, then print its SHA-256."""
import argparse
import re
import hashlib
from pathlib import Path
import struct
import zipfile


def check_elf(data):
    if len(data) < 64 or data[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", data, 18)[0] != 183:
        raise ValueError("expected AArch64 ELF64")
    offset, = struct.unpack_from("<Q", data, 32)
    size, count = struct.unpack_from("<HH", data, 54)
    if size != 56 or offset + size * count > len(data):
        raise ValueError("invalid program headers")
    found = False
    for index in range(count):
        kind, _, pos, addr, _, _, _, align = struct.unpack_from("<II6Q", data, offset + index * size)
        if kind == 1:
            found = True
            if align < 16384 or align & (align - 1) or (pos - addr) % 16384:
                raise ValueError("PT_LOAD is not 16 KiB compatible")
    if not found:
        raise ValueError("no PT_LOAD")


def validate_signer(report, pin):
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]+)$", report, re.M)
    if (not re.fullmatch("[a-f0-9]{64}", pin) or [d.lower() for d in digests] != [pin]
            or "android debug" in report.lower()):
        raise ValueError("unapproved signer or debug certificate")


def validate_release(entries, base, pin):
    if not base.startswith('https://') or not pin:
        raise ValueError("missing release configuration")
    for name in entries:
        if name.endswith((".acimg", ".key", ".pem", ".crt", ".der")) or "remote_lab" in name or "test_loopback" in name:
            raise ValueError("unexpected test asset or image " + name)
    code = b"".join(entries[n] for n in entries if n.endswith((".dex", ".arsc", ".xml", ".js")))
    if base.encode() not in code or pin.encode() not in code:
        raise ValueError("missing pinned runtime")
    if b"https://app.emocio.dev/d/" not in code or b"relay.emocio.dev" not in code:
        raise ValueError("missing production relay endpoints")
    for address in ("10.0.2.2", "10.0.2.15", "http://127.0.0.1:18791/"):
        if any(address.encode(enc) in code for enc in ("utf-8", "utf-16-le")):
            raise ValueError("lab endpoint in release")


def check(apk, phone, release=None):
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        if len(names) != len(z.infolist()):
            raise ValueError("duplicate APK entry")
        native = {name for name in names if name.startswith("lib/")}
        runtime = "assets/runtime/"
        required = {"liblaunch.so", "libqemu.so", "libloader.so", "libandroidhost.so"}
        for line in z.read(runtime + "libraries.txt").decode().splitlines():
            required.add(line.split()[1])
        if not {"lib/arm64-v8a/" + name for name in required} <= native:
            raise ValueError("missing native runtime")
        for name in sorted(native):
            if not name.startswith("lib/arm64-v8a/") or z.getinfo(name).compress_type != zipfile.ZIP_DEFLATED:
                raise ValueError("expected compressed ARM64 library " + name)
            try:
                check_elf(z.read(name))
            except ValueError as exc:
                raise ValueError(f"{name}: {exc}") from exc
        if release:
            validate_release({n: z.read(n) if n.endswith((".dex", ".arsc", ".xml", ".js")) else b""
                              for n in names}, *release)
        for manifest in ("terminal.txt", "manifest.txt"):
            for line in z.read(runtime + manifest).decode().splitlines():
                if not release:
                    z.getinfo(runtime + line.split()[0] + ".acimg")
        if phone:
            package = "dev.emocio.phone"
            manifest = z.read("AndroidManifest.xml")
            if not any(package.encode(codec) in manifest for codec in ("utf-16-le", "utf-8")):
                raise ValueError("expected phone application ID")
            for name in names:
                if ("remote_lab" in name or name.endswith((".crt", ".pem", ".key", ".der"))
                        or name.startswith("res/raw/")):
                    raise ValueError("unexpected lab or trust resource " + name)
                if name.endswith((".dex", ".xml", ".arsc", ".js", ".html")):
                    data = z.read(name)
                    if any(ip.encode(codec) in data for ip in ("10.0.2.15", "10.0.2.2")
                           for codec in ("utf-8", "utf-16-le")):
                        raise ValueError("AVD address in " + name)
    digest = hashlib.sha256()
    with apk.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    print(f"{len(native)} ARM64 ELF files verified for 16 KiB alignment")
    print(f"{digest.hexdigest()}  {apk}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--phone", action="store_true")
    parser.add_argument("--release", nargs=2, metavar=("BASE", "PIN"))
    parser.add_argument("--signer", nargs=2, metavar=("REPORT", "CERT_SHA256"))
    args = parser.parse_args()
    try:
        if args.signer:
            validate_signer(Path(args.signer[0]).read_text(), args.signer[1])
        check(args.apk, args.phone, args.release)
    except (ValueError, KeyError, IndexError, OSError, zipfile.BadZipFile) as exc:
        parser.error(str(exc))
