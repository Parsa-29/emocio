#!/bin/sh
# No deployment. Distribution signing is performed on the offline signer.
set -eu
cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:-"$HOME/Library/Android/sdk"}
export ANDROID_HOME="$sdk"
bt="$sdk/build-tools/36.0.0"
mode=${1:-}
out=build/release-candidate
mkdir -p "$out"
case "$mode" in
  prepare)
    draft=$(python3 -B tools/check-apk.py --draft)
    printf '%s\n' "$draft" > "$out/draft.md"
    echo "Local release draft written to $out/draft.md"
    exit 0
    ;;
  rehearse)
    feed=build/runtime-feed
    export RUNTIME_PUBLIC_KEY="$(cat "$feed/public.txt")"
    base=https://download.example.invalid/
    ;;
  check-feed|build|verify)
    feed=${RUNTIME_FEED:?absolute path to signed release directory}
    : "${RUNTIME_PUBLIC_KEY:?pin release SPKI separately}"
    base=https://download.emocio.dev/
    if [ -e "$feed/public.txt" ] ||
       [ "$RUNTIME_PUBLIC_KEY" = "$(cat build/runtime-feed/public.txt 2>/dev/null || true)" ] ||
       [ "$RUNTIME_PUBLIC_KEY" = "$(cat build/onboarding-feed/public.txt 2>/dev/null || true)" ]; then
      echo "Refusing lab runtime" >&2
      exit 2
    fi
    ;;
  *) echo "Use prepare, check-feed, rehearse, build or verify <signed.apk>" >&2; exit 2 ;;
esac
if [ "$mode" = rehearse ]; then
    node tools/runtime/origin.mjs --check "$feed"
else
    node tools/runtime/origin.mjs --check-release "$feed"
fi
python3 -I -B tools/runtime/check_guest.py "$feed"
if [ "$mode" = check-feed ]; then exit 0; fi
inspect() {
    "$bt/zipalign" -c -P 16 4 "$1"
    "$bt/aapt" dump badging "$1" >"$out/badging.txt"
    "$bt/aapt" dump resources "$1" >"$out/resources.txt"
    grep -q 'dev.emocio:bool/hosted_relay: t=0x12 d=0xffffffff' "$out/resources.txt"
    grep -q 'dev.emocio:bool/sealed_lab: t=0x12 d=0x00000000' "$out/resources.txt"
    python3 -B tools/check-apk.py --badging "$out/badging.txt" --dexdump "$bt/dexdump" --release "$base" "$RUNTIME_PUBLIC_KEY" "$@"
}
unsigned="$out/Emocio-unsigned.apk"
if [ "$mode" != verify ]; then
    set -- -PproductionRelay "-PruntimeBase=$base" "-PruntimeKey=$RUNTIME_PUBLIC_KEY"
    if [ "$mode" = build ]; then
        set -- "$@" -PdeviceEnrollment -PselfService
    fi
    ./gradlew --offline :app:assembleRelease :app:testReleaseUnitTest :app:lintRelease "$@"
    built=app/build/outputs/apk/release/app-release-unsigned.apk
    inspect "$built"
    if [ "$mode" = build ]; then
        cp "$built" "$unsigned"
        shasum -a 256 "$unsigned"
        exit 0
    fi
    apk="$out/Emocio-REHEARSAL.apk"
    "$bt/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-key-alias androiddebugkey \
        --ks-pass pass:android --key-pass pass:android --out "$apk" "$built"
else
    apk=${2:?signed APK path}
    : "${APK_CERT_SHA256:?expected lowercase SHA-256 of release certificate}"
    # minSdk 26 supports v2. No changes to the ZIP entries are expected after offline signing.
    python3 - "$unsigned" "$apk" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as a, zipfile.ZipFile(sys.argv[2]) as b:
    if sorted(a.namelist()) != sorted(b.namelist()) or any(a.read(n) != b.read(n) for n in a.namelist()):
        raise SystemExit('Signed APK payload differs from reviewed build')
PY
fi
"$bt/apksigner" verify --verbose --print-certs "$apk" >"$out/signer.txt"
grep -E '^Verified using v[23] .*: true' "$out/signer.txt"
if [ "$mode" = verify ]; then
    inspect "$apk" --signer "$out/signer.txt" "$APK_CERT_SHA256"
else
    inspect "$apk"
    echo "Rehearsal only. Debug certificate and non-routable runtime."
fi
(
    cd "$(dirname "$apk")"
    file=$(basename "$apk")
    shasum -a 256 "$file" > "$file.sha256"
    shasum -a 256 -c "$file.sha256"
)
