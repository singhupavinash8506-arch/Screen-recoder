#!/usr/bin/env bash
# Signs the unsigned release APK with apksigner. Used by CI only.
#
# Release signing: set these repository secrets (Settings > Secrets and variables > Actions):
#   MSR_KEYSTORE_BASE64   base64 of your .jks/.p12 keystore (never commit the file)
#   MSR_KEYSTORE_PASSWORD keystore password
#   MSR_KEY_ALIAS         key alias
#   MSR_KEY_PASSWORD      key password (often the same as the keystore password)
#
# Without those secrets (for example on pull requests from forks) the APK is signed with a
# throw-away key generated inside this job and labelled "test-signed". Such a build installs,
# but every build has a different certificate, so it cannot update a previous install and must
# never be published as an official release.
set -euo pipefail

SDK="${ANDROID_HOME:?ANDROID_HOME not set}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
IN="app/build/outputs/apk/release/app-release-unsigned.apk"
[ -f "$IN" ] || { echo "missing $IN (run assembleRelease first)"; exit 1; }
TMP="${RUNNER_TEMP:-$(mktemp -d)}"

VERSION="$("$BT/aapt2" dump badging "$IN" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")"
ALIGNED="$TMP/aligned.apk"
"$BT/zipalign" -p -f 4 "$IN" "$ALIGNED"
mkdir -p dist

if [ -n "${KEYSTORE_B64:-}" ] && [ -n "${KEYSTORE_PASSWORD:-}" ] && [ -n "${KEY_ALIAS:-}" ]; then
  KIND="release"
  KS="$TMP/release.keystore"
  umask 077
  printf '%s' "$KEYSTORE_B64" | base64 -d > "$KS"
  export KEY_PASSWORD="${KEY_PASSWORD:-$KEYSTORE_PASSWORD}"
  OUT="dist/MasterScreenRecorder-$VERSION-$KIND.apk"
  "$BT/apksigner" sign --ks "$KS" --ks-pass env:KEYSTORE_PASSWORD \
    --ks-key-alias "$KEY_ALIAS" --key-pass env:KEY_PASSWORD --out "$OUT" "$ALIGNED"
  rm -f "$KS"
else
  KIND="test-signed"
  echo "::warning::Signing secrets are not set. Building a TEST-SIGNED APK with a throw-away key. Do not publish it."
  KS="$TMP/test.p12"
  umask 077
  TEST_PASS="$(head -c 24 /dev/urandom | od -An -tx1 | tr -d " \n")"
  export TEST_PASS
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -storepass:env TEST_PASS -keypass:env TEST_PASS \
    -alias test -keyalg RSA -keysize 3072 -validity 365 \
    -dname "CN=Master Screen Recorder TEST BUILD - not an official release" >/dev/null 2>&1
  OUT="dist/MasterScreenRecorder-$VERSION-$KIND.apk"
  "$BT/apksigner" sign --ks "$KS" --ks-pass env:TEST_PASS --key-pass env:TEST_PASS --out "$OUT" "$ALIGNED"
  rm -f "$KS"
fi
rm -f "$ALIGNED" "$OUT.idsig"

echo "Signed ($KIND): $OUT"
if [ -n "${GITHUB_ENV:-}" ]; then
  echo "SIGNED_APK=$OUT" >> "$GITHUB_ENV"
  echo "SIGN_KIND=$KIND" >> "$GITHUB_ENV"
fi
