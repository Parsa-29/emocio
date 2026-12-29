#!/bin/sh
set -eu
signer=$1
test -x "$signer"
d=$(mktemp -d)
printf 'invalid' > "$d/wrong"
expect_refusal() {
  if "$signer" "$@" >"$d/out" 2>&1; then exit 1; fi
  grep -q 'Refused' "$d/out"
}
expect_refusal catalog "$d/wrong" "$d/sig" 00
expect_refusal apk "$d/wrong" "$d/apk" 00
expect_refusal unexpected
test ! -e "$d/sig" && test ! -e "$d/apk"
echo 'PASS signing input guards'
