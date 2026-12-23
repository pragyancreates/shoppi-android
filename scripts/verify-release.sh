#!/usr/bin/env bash
# Hosted disposable runner only. No signing inputs or outputs leave the VM.
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export PATH="$ANDROID_HOME/build-tools/36.0.0:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
build() {
  ./gradlew --max-workers=2 --console=plain --no-configuration-cache "$@" >"$tmp/log" 2>&1
}
for task in assembleRelease bundleRelease assemble bundle packageRelease packageReleaseBundle; do
  echo "Checking unsigned :app:$task"
  if build ":app:$task"; then
    echo "Unexpected success"; exit 1
  fi
  grep -q 'Release signing credentials missing' "$tmp/log" || { tail -50 "$tmp/log"; exit 1; }
  if find app/build -ipath '*/release/*' \( -name '*.apk' -o -name '*.aab' \) | grep .; then
    exit 1
  fi
done
build :app:assembleDebug :app:assembleBenchmark || { tail -50 "$tmp/log"; exit 1; }

export SHOPPI_RELEASE_STORE_FILE="$tmp/ci.p12" SHOPPI_RELEASE_KEY_ALIAS=fixture
SHOPPI_RELEASE_STORE_PASSWORD=$(openssl rand -hex 24)
export SHOPPI_RELEASE_STORE_PASSWORD SHOPPI_RELEASE_KEY_PASSWORD="$SHOPPI_RELEASE_STORE_PASSWORD"
keytool -genkeypair -keystore "$SHOPPI_RELEASE_STORE_FILE" -alias fixture \
  -storepass:env SHOPPI_RELEASE_STORE_PASSWORD -keyalg RSA -dname CN=QA08 -validity 2
cert=$(keytool -exportcert -keystore "$SHOPPI_RELEASE_STORE_FILE" -alias fixture \
  -storepass:env SHOPPI_RELEASE_STORE_PASSWORD | sha256sum | cut -d' ' -f1)
for suffix in Release ''; do
  echo "Checking signed assemble$suffix and bundle$suffix"
  build ":app:assemble$suffix" ":app:bundle$suffix" || {
    grep -E '^> Task :[a-zA-Z0-9:]+ FAILED$' "$tmp/log" || true
    echo 'Signed build failed'; exit 1
  }
  apk=app/build/outputs/apk/release/app-release.apk
  aab=app/build/outputs/bundle/release/app-release.aab
  apksigner verify --print-certs "$apk" >"$tmp/apk"
  grep -Fx "Signer #1 certificate SHA-256 digest: $cert" "$tmp/apk"
  jarsigner -verify -strict -keystore "$SHOPPI_RELEASE_STORE_FILE" \
    -storepass:env SHOPPI_RELEASE_STORE_PASSWORD "$aab" fixture
  sha256sum "$apk" "$aab"
done
test -s app/build/outputs/mapping/release/mapping.txt
grep -F 'com.google.mlkit.vision.barcode.internal.BarcodeRegistrar' app/build/outputs/mapping/release/seeds.txt
pwsh -File scripts/verify-release-manifest.ps1
apkanalyzer manifest print "$apk" >"$tmp/manifest.xml"
python3 scripts/verify-release-apk.py "$tmp/manifest.xml" "$apk"
