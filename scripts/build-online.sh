#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK path}"
tools="$ANDROID_HOME/build-tools/35.0.0"
signing="${SHAG_SIGNING_DIR:-$HOME/.android/shag-online}"
test -s "$signing/signing.p12" && test -s "$signing/signing.pass" || {
    echo "Missing online signing keystore or its password file." >&2
    exit 1
}
./gradlew -PshagOnline=true :app:assembleRelease
mkdir -p dist
release=app/build/outputs/apk/release/app-release-unsigned.apk
version=$("$tools/aapt2" dump badging "$release" | sed -n "1s/.*versionName='\([^']*\)'.*/\1/p")
test -n "$version"
out="dist/shag-za-shag-online-$version.apk"
"$tools/zipalign" -c -P 16 4 "$release"
"$tools/apksigner" sign --ks "$signing/signing.p12" --ks-pass "file:$signing/signing.pass" \
    --v4-signing-enabled false --out "$out" "$release"
"$tools/apksigner" verify --print-certs "$out"
"$tools/aapt2" dump badging "$out" | head -1
