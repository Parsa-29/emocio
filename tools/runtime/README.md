# Emocio runtime feed

## Local ARM64 emulator

Use JDK 17 and Python 3.11+. Start with the packaged runtime produced by
[the Linux build](../../lab/linux/APP.md). Keep the feed and binaries under
ignored build directories. From the repository root run

    java tools/runtime/Catalog.java build/one-tap/assets/runtime build/runtime-feed 1 --lab
    python3 -B tools/runtime/serve.py build/runtime-feed --interrupt-once

The destination must be new. The generator checks both manifests, verifies
each gzip image against its declared length and SHA-256, then publishes the
staged directory. Both packed and uncompressed sizes must fit the client's
2 GiB per-file limit. The version is a positive signed 64-bit decimal integer.

Each lab run creates a fresh temporary P-256 signing key in memory. Pin the
trimmed Base64 value in public.txt in the isolated test build. Keep this feed
for retries and offline restarts. Regenerating it produces a different trust
anchor even at the same version.

The lab server listens only on 127.0.0.1:18791. The dedicated lab APK uses
ADB reverse on this port to reach the host loopback. Only the two catalog files and the five .acimg
files are accessible. The optional --interrupt-once switch truncates the
first full Linux image transfer at 4 MiB. On retry expect a 206 response
with a nonzero offset. The server handles a single byte range starting at an
explicit offset. End it with Ctrl+C. Never expose this HTTP test server publicly.

Run the synthetic suite with

    python3 -B -m unittest discover -s tools/runtime -v

It compiles the generator with warnings as errors, uses OpenSSL to check
the lab signature independently, and exercises a disposable loopback port.

## Detached release signing

Use --unsigned in place of --lab and choose a new version and directory.
Review the source manifests and built images before authorizing a release.
Transfer catalog.txt unchanged to the offline signing system. Its ASCII
bytes include a final LF. The header is emocio-1 followed by a space and
the version. Each of the next five lines uses this space-separated format

    NAME PLAIN_BYTES PLAIN_SHA256 PACKED_BYTES PACKED_SHA256 ALLOCATED_BYTES

Digests are lowercase hex. Allocation estimates count nonzero 256 KiB
blocks and the final block at its actual length, including an all-zero tail.
The generator reads NAME.acimg and publishes PACKED_SHA256.NAME.acimg.
Keep older objects reachable for repair and first use of another disk. Publish
all objects before replacing the signed catalog and signature together.

Have the release signer sign the exact catalog bytes using ECDSA P-256 and
SHA-256. Encode its ASN.1 DER signature in standard Base64 on one line as
catalog.sig. Pin the matching public key separately in the client as Base64
of X.509 SubjectPublicKeyInfo DER. Verify the signature with that pinned
key before distribution. Keep private keys on the signer. Serve only
catalog.txt, catalog.sig and the five packed images over HTTPS with byte
ranges enabled and no content transformation. Keep each published version
immutable.
