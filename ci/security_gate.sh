#!/usr/bin/env bash
# Security gate for Master Screen Recorder (SECURITY_BUILD_RULES_FOR_AI.md, section 7).
# Usage: ci/security_gate.sh path/to/app.apk
# Fails (exit 1) on the first violation. Needs aapt2 (Android build-tools); apksigner is optional.
set -euo pipefail

APK="${1:-}"
[ -n "$APK" ] && [ -f "$APK" ] || { echo "usage: $0 app.apk"; exit 2; }

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$SDK" ] || { echo "ANDROID_HOME is not set"; exit 2; }
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
AAPT2="$BT/aapt2"
[ -x "$AAPT2" ] || { echo "aapt2 not found in $BT"; exit 2; }

fail() { echo "SECURITY GATE FAILED: $1"; exit 1; }
pass() { echo "  ok  $1"; }

PKG="com.master.screenrecorder"
MAIN="$PKG.ui.MainActivity"
TRUE_RE='=(true|[(]type 0x12[)]0xffffffff)'

BADGING="$("$AAPT2" dump badging "$APK")"
XML="$("$AAPT2" dump xmltree --file AndroidManifest.xml "$APK")"

echo "Security gate: $APK"

# 1. Permissions: exactly the whitelist, nothing else.
ALLOWED="android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION
android.permission.POST_NOTIFICATIONS
android.permission.RECORD_AUDIO
android.permission.FOREGROUND_SERVICE_MICROPHONE
android.permission.SYSTEM_ALERT_WINDOW"
ACTUAL="$(echo "$BADGING" | sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p" | sort -u)"
EXTRA="$(comm -13 <(echo "$ALLOWED" | sort -u) <(echo "$ACTUAL"))"
[ -z "$EXTRA" ] || fail "permission(s) outside the whitelist: $(echo "$EXTRA" | tr '\n' ' ')"
echo "$BADGING" | grep -q "uses-permission: name='android.permission.INTERNET'" && fail "INTERNET permission present"
echo "$BADGING" | grep -Eq "name='android.permission.(ACCESS_NETWORK_STATE|READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|READ_MEDIA_[A-Z_]+|CAMERA|ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION|READ_PHONE_STATE|READ_CALL_LOG|PROCESS_OUTGOING_CALLS|READ_CONTACTS|READ_SMS|RECEIVE_SMS|SEND_SMS|RECEIVE_BOOT_COMPLETED|REQUEST_INSTALL_PACKAGES|QUERY_ALL_PACKAGES|BIND_ACCESSIBILITY_SERVICE|BIND_DEVICE_ADMIN|SCHEDULE_EXACT_ALARM|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)'" \
  && fail "banned permission"
pass "permissions match the whitelist"

# 2. Not debuggable, not test-only.
echo "$BADGING" | grep -q "application-debuggable" && fail "debuggable build"
echo "$XML" | grep -Eq "android:debuggable\(0x[0-9a-f]+\)$TRUE_RE" && fail "android:debuggable=true"
echo "$BADGING" | grep -q "testOnly" && fail "testOnly APK"
echo "$XML" | grep -Eq "android:testOnly\(0x[0-9a-f]+\)$TRUE_RE" && fail "android:testOnly=true"
pass "not debuggable, not testOnly"

# 3. Backup off, cleartext off, extraction rules present.
echo "$XML" | grep -Eq "android:allowBackup\(0x[0-9a-f]+\)=(false|[(]type 0x12[)]0x0)" || fail "allowBackup is not explicitly false"
echo "$XML" | grep -Eq "android:usesCleartextTraffic\(0x[0-9a-f]+\)$TRUE_RE" && fail "usesCleartextTraffic is true"
echo "$XML" | grep -q "android:dataExtractionRules" || fail "dataExtractionRules missing"
echo "$XML" | grep -q "android:sharedUserId" && fail "sharedUserId is set"
pass "backup off, cleartext off, extraction rules set"

# 4. Components: exactly one exported (MainActivity); no receivers/providers; no filters on services.
REPORT="$(echo "$XML" | awk -v TRE="$TRUE_RE" '
  function flush() { if (kind != "") print kind "|" name "|" exported "|" filters; kind=""; name=""; exported="unset"; filters=0 }
  /E: (activity|activity-alias|service|receiver|provider) / {
    flush(); kind=$2; next
  }
  /E: application / { flush(); next }
  kind != "" && /:name\(0x01010003\)=/ && name == "" { match($0, /"[^"]*"/); name=substr($0, RSTART+1, RLENGTH-2); next }
  kind != "" && /:exported\(0x01010010\)/ { exported = ($0 ~ TRE) ? "true" : "false"; next }
  kind != "" && /E: intent-filter/ { filters++ }
  END { flush() }
')"
echo "$REPORT" | grep -Eq "^(receiver|provider)\|" && fail "manifest contains a receiver or provider: $(echo "$REPORT" | grep -E "^(receiver|provider)" | cut -d'|' -f2 | tr '\n' ' ')"
EXPORTED="$(echo "$REPORT" | awk -F'|' '$3=="true" || ($3=="unset" && $4>0) {print $2}')"
[ "$(echo "$EXPORTED" | grep -c .)" -eq 1 ] || fail "expected exactly one exported component, found: $(echo "$EXPORTED" | tr '\n' ' ')"
[ "$EXPORTED" = "$MAIN" ] || fail "the exported component is not $MAIN: $EXPORTED"
echo "$REPORT" | awk -F'|' '$1=="service" && ($3!="false" || $4>0) {bad=1} END {exit bad?0:1}' && fail "a service is exported or has an intent-filter"
echo "$REPORT" | awk -F'|' -v M="$MAIN" '$2!=M && $4>0 {bad=1} END {exit bad?0:1}' && fail "an intent-filter exists outside $MAIN"
echo "$XML" | grep -q "android.intent.category.BROWSABLE" && fail "BROWSABLE deep link registered"
echo "$XML" | grep -q "android.intent.action.BOOT_COMPLETED" && fail "boot receiver registered"
echo "$XML" | grep -q "android.accessibilityservice" && fail "accessibility service declared"
pass "exactly one exported component ($MAIN), no receivers/providers/deep links"

# 5. Recorder service type.
echo "$REPORT" | grep -q "^service|$PKG.recorder.RecorderService|false|0$" || fail "RecorderService must be exported=false with no intent-filter"
pass "RecorderService not exported"

# 6. APK contents: no native code, no dynamic code, no WebView, no shell exec, no URLs in code.
LIST="$(unzip -Z1 "$APK")"
echo "$LIST" | grep -q "^lib/" && fail "native libraries present"
echo "$LIST" | grep -Eq "^assets/.*\.(dex|jar|apk|so)$" && fail "loadable code in assets"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
unzip -q -o "$APK" 'classes*.dex' -d "$TMP"
DEXSTR="$(cat "$TMP"/classes*.dex | strings -n 6)"
echo "$DEXSTR" | grep -q "Landroid/webkit/WebView;" && fail "WebView referenced"
echo "$DEXSTR" | grep -q "Ldalvik/system/DexClassLoader;" && fail "DexClassLoader referenced"
echo "$DEXSTR" | grep -q "Ldalvik/system/PathClassLoader;" && fail "PathClassLoader referenced"
echo "$DEXSTR" | grep -q "Landroid/accessibilityservice/AccessibilityService;" && fail "AccessibilityService referenced"
echo "$DEXSTR" | grep -qx "exec" && echo "$DEXSTR" | grep -q "Ljava/lang/Runtime;" && fail "Runtime.exec referenced"
echo "$DEXSTR" | grep -q "Ljava/lang/ProcessBuilder;" && fail "ProcessBuilder referenced"
echo "$DEXSTR" | grep -q "getExternalStorageDirectory" && fail "getExternalStorageDirectory referenced"
URLS="$(echo "$DEXSTR" | grep -Eo "https?://[A-Za-z0-9./_-]+" | grep -v "^http://schemas.android.com" | sort -u || true)"
[ -z "$URLS" ] || fail "URL(s) found in code: $(echo "$URLS" | tr '\n' ' ')"
echo "$DEXSTR" | grep -Eq "^(file://)" && fail "file:// literal in code"
echo "$DEXSTR" | grep -Eq "android/util/Log;" && echo "  note: android.util.Log is referenced (it should be stripped by R8)"
pass "no native/dynamic code, WebView, exec, external-storage root or URLs in dex"

# 7. Signature (only when the APK is signed).
if [ -x "$BT/apksigner" ] && ! echo "$APK" | grep -q "unsigned"; then
  "$BT/apksigner" verify --verbose "$APK" | grep -q "Verified using v2 scheme (APK Signature Scheme v2): true" \
    || fail "APK is not signed with APK Signature Scheme v2"
  pass "APK signature v2 verified"
fi

echo "Security gate passed"
