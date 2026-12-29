#!/bin/bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export EMOCIO_SYNTHETIC_ROOT="$tmp"
swiftc -D BACKUP_TEST EmocioBackup.swift -o "$tmp/test"
src="$tmp/Signing/v1"
mkdir -p "$src"
for item in android catalog; do openssl rand -base64 32 | tr -d '\n' >"$tmp/$item"; done
keytool -genkeypair -alias emocio -keyalg RSA -keysize 2048 -storetype PKCS12 -keystore "$src/android.p12" -storepass:file "$tmp/android" -dname CN=Fixture 2>/dev/null
keytool -exportcert -alias emocio -keystore "$src/android.p12" -storepass:file "$tmp/android" | shasum -a 256 | cut -c1-64 | tr -d '\n' >"$src/certificate.sha256"
ssl=/opt/homebrew/opt/openssl@3/bin/openssl
"$ssl" genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -aes-256-cbc -pass file:"$tmp/catalog" -out "$src/catalog.pem"
"$ssl" pkey -in "$src/catalog.pem" -passin file:"$tmp/catalog" -pubout -outform DER | "$ssl" base64 -A >"$src/catalog.spki"
reject() { if "$tmp/test" "$@" >/dev/null 2>&1; then echo "Expected refusal: $1"; exit 1; fi; }
export EMOCIO_FAIL_AT=beforePublish
reject backup
test ! -e "$tmp/Backups/signing-v1.emociobackup"
test -f "$tmp/recovery"
unset EMOCIO_FAIL_AT
"$tmp/test" backup
file="$tmp/Backups/signing-v1.emociobackup"
test "$(stat -f %Lp "$file")" = 600
reject backup
reject restore
mv "$tmp/recovery" "$tmp/old"
openssl rand -base64 32 | tr -d '\n' > "$tmp/recovery"
reject verify
mv "$tmp/old" "$tmp/recovery"
cp "$file" "$tmp/pristine"
printf x >>"$file"
reject verify
mv "$tmp/pristine" "$file"
mv "$src" "$tmp/original"
mv "$tmp/android" "$tmp/origA"
reject restore
test ! -e "$src"
mv "$tmp/catalog" "$tmp/origC"
export EMOCIO_FAIL_AT=afterAndroid
reject restore
test -f "$tmp/android"
test ! -e "$tmp/catalog"
test ! -e "$src"
unset EMOCIO_FAIL_AT
openssl rand -base64 32 | tr -d '\n' > "$tmp/catalog"
reject restore
mv "$tmp/catalog" "$tmp/conflict"
"$tmp/test" restore
for f in android.p12 catalog.pem certificate.sha256 catalog.spki; do cmp "$tmp/original/$f" "$src/$f"; done
cmp "$tmp/android" "$tmp/origA"
cmp "$tmp/catalog" "$tmp/origC"
"$tmp/test" verify
echo 'PASS independent restore, pins, no overwrite, incorrect key, tampering'
