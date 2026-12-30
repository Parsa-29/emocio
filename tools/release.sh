#!/bin/sh
# No deployment. Distribution signing is performed on the offline signer.
set -eu
cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:-"$HOME/Library/Android/sdk"}
export ANDROID_HOME="$sdk"
bt="$sdk/build-tools/36.0.0"
mode=${1:-}
out=build/release-candidate
gradleMode=--offline
mkdir -p "$out"
case "$mode" in
  prepare)
    draft=$(python3 -B tools/check-apk.py --draft)
    printf '%s\n' "$draft" > "$out/draft.md"
    echo "Local release draft written to $out/draft.md"
    exit 0
    ;;
  candidate|rehearse)
    if [ "$mode" = candidate ]; then
        # A hosted runner starts with no cache. Local runs must have all inputs cached.
        if [ "${2:-}" = --ci ] && [ "${GITHUB_ACTIONS:-}" = true ]; then
            gradleMode=--no-daemon
        fi
        draft=$(python3 -B tools/check-apk.py --draft)
        scratch=$(mktemp -d "$out/.rehearsal.XXXXXXXX")
        trap 'rm -rf -- "$scratch"' EXIT
        feed="$scratch/feed"
        ./gradlew "$gradleMode" :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
        python3 -B tools/check-apk.py app/build/outputs/apk/debug/app-debug.apk
        version=$(node --input-type=module -e 'import {releaseCatalogs} from "./tools/runtime/origin.mjs"; console.log(releaseCatalogs.at(-1))')
        java tools/runtime/Catalog.java build/one-tap/assets/runtime "$feed" "$version" --lab
    else
        feed=build/runtime-feed
    fi
    RUNTIME_PUBLIC_KEY=$(cat "$feed/public.txt")
    export RUNTIME_PUBLIC_KEY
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
  *) echo "Use prepare, candidate, check-feed, rehearse, build or verify <signed.apk>" >&2; exit 2 ;;
esac
if [ "$mode" = rehearse ] || [ "$mode" = candidate ]; then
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
    ./gradlew "$gradleMode" :app:assembleRelease :app:testReleaseUnitTest :app:lintRelease "$@"
    built=app/build/outputs/apk/release/app-release-unsigned.apk
    inspect "$built"
    if [ "$mode" = candidate ]; then
        name=Emocio-REHEARSAL-unsigned.apk
        cp "$built" "$scratch/$name"
        (
            cd "$scratch"
            shasum -a 256 "$name" > "$name.sha256"
            shasum -a 256 -c "$name.sha256"
        )
        printf '%s\n' "$draft" > "$scratch/draft.md"
        mv "$scratch/$name" "$scratch/$name.sha256" "$scratch/draft.md" "$out/"
        echo "Unsigned rehearsal only. Do not install, sign or distribute this APK."
        exit 0
    fi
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
