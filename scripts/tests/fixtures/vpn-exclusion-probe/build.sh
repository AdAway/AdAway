#!/usr/bin/env bash
# Builds disposable QA APKs only. No Gradle, adb, device selection or installation.
set -euo pipefail
src=$(cd "$(dirname "$0")" && pwd)
mkdir -p "${1:?Usage: bash build.sh OUTPUT_DIRECTORY}"
out=$(cd "$1" && pwd)
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_SDK_ROOT or ANDROID_HOME}}
bt="$sdk/build-tools/${BUILD_TOOLS_VERSION:-36.0.0}"
android="$sdk/platforms/android-${COMPILE_SDK:-36}/android.jar"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes" "$work/dex"
javac -source 8 -target 8 -Xlint:-options -cp "$android" -d "$work/classes" "$src/ProbeActivity.java"
jar cf "$work/probe.jar" -C "$work/classes" .
"$bt/d8" --min-api 29 --lib "$android" --output "$work/dex" "$work/probe.jar"
key="$out/fixture-only.p12"
if [[ ! -f "$key" ]]; then
    keytool -genkeypair -storetype PKCS12 -keystore "$key" -alias fixture -keyalg RSA \
        -keysize 2048 -validity 365 -dname 'CN=Disposable VPN exclusion QA' \
        -storepass fixture-only -keypass fixture-only
fi
for id in a b; do
    pkg="org.adaway.qa.exclusion.$id"
    "$bt/aapt2" link -I "$android" --manifest "$src/AndroidManifest.xml" \
        --rename-manifest-package "$pkg" -o "$work/raw.apk"
    (cd "$work/dex" && zip -q "$work/raw.apk" classes.dex)
    "$bt/zipalign" -f 4 "$work/raw.apk" "$work/aligned.apk"
    "$bt/apksigner" sign --ks "$key" --ks-pass pass:fixture-only --ks-key-alias fixture \
        --out "$out/$pkg.apk" "$work/aligned.apk"
    "$bt/apksigner" verify "$out/$pkg.apk"
    printf '%s\n' "$out/$pkg.apk"
done
