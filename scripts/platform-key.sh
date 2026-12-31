#!/bin/sh
# Prepares keys/platform.jks for the "system" flavor from the publicly documented AOSP test key.
# The vendor APK is signed with that same key, so head units that run it accept ours as a system app.
set -eu
cd "$(dirname "$0")/.."
base="https://android.googlesource.com/platform/build/+/refs/heads/main/target/product/security"
expected="C8:A2:E9:BC:CF:59:7C:2F:B6:DC:66:BE:E2:93:FC:13:F2:FC:47:EC:77:BC:6B:2B:0D:52:C1:1F:51:19:2A:B8"
mkdir -p keys
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
curl -fsSL "$base/platform.pk8?format=TEXT" | base64 -d > "$tmp/platform.pk8"
curl -fsSL "$base/platform.x509.pem?format=TEXT" | base64 -d > "$tmp/platform.pem"
actual=$(openssl x509 -in "$tmp/platform.pem" -noout -fingerprint -sha256 | cut -d= -f2)
[ "$actual" = "$expected" ] || { echo "Unexpected certificate: $actual" >&2; exit 1; }
openssl pkcs8 -inform DER -nocrypt -in "$tmp/platform.pk8" -out "$tmp/key.pem"
openssl pkcs12 -export -name platform -inkey "$tmp/key.pem" -in "$tmp/platform.pem" -out keys/platform.jks -passout pass:android
echo "keys/platform.jks is ready"
