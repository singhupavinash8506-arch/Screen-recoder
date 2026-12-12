# Secure Screen Recorder - Build Rules for the AI (MUST / MUST NOT)

Read `SECURITY_THREAT_MODEL.md` first. This file is the checklist and code patterns you
follow while generating the project. If a rule conflicts with a feature request, the rule
wins unless the human explicitly approves an exception and you document it in `SECURITY.md`.

Project goals: offline screen recorder, Java or Kotlin, no third-party libraries,
`minSdk 29`, `targetSdk` = latest stable, visible recording at all times, user-initiated only.

---

## 1. Absolute rules (never break)

1. MUST NOT declare `android.permission.INTERNET` or `ACCESS_NETWORK_STATE`. The app is offline.
2. MUST NOT start recording without a user tap in our own UI AND a fresh system MediaProjection consent.
3. MUST NOT store, serialize, or pass around the MediaProjection result `Intent` or token beyond the single recording.
4. MUST NOT hide the launcher icon, auto-start on boot, run silently, or accept remote/other-app commands.
5. MUST NOT bypass `FLAG_SECURE` (protected apps record black; that is correct).
6. MUST NOT record phone-call audio or request phone-state permissions.
7. MUST NOT include analytics, ads, crash reporters, WebView, native code, dynamic code loading, or reflection tricks.
8. MUST NOT use `AccessibilityService`, device admin, root checks that run shell commands, or `Runtime.exec`.
9. MUST NOT log recording names, URIs, or content in release builds.
10. MUST NOT commit keystores, passwords, or tokens.

## 2. Permission whitelist

Allowed in the manifest (and nothing else without written approval):

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"/>
<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>       <!-- runtime prompt, Android 13+ -->
<!-- Optional features, add only if the user chose that feature: -->
<uses-permission android:name="android.permission.RECORD_AUDIO"/>             <!-- mic, runtime prompt -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE"/>
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>      <!-- floating button only -->
```

Banned: INTERNET, READ/WRITE_EXTERNAL_STORAGE, MANAGE_EXTERNAL_STORAGE, CAMERA, LOCATION,
READ_PHONE_STATE, READ_CONTACTS, SMS, RECEIVE_BOOT_COMPLETED, REQUEST_INSTALL_PACKAGES,
QUERY_ALL_PACKAGES, BIND_ACCESSIBILITY_SERVICE, BIND_DEVICE_ADMIN.

## 3. Hardened manifest skeleton

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <!-- permissions from the whitelist only -->

    <application
        android:allowBackup="false"
        android:fullBackupContent="false"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:usesCleartextTraffic="false"
        android:taskAffinity=""
        android:label="@string/app_name">

        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>

        <service
            android:name=".RecorderService"
            android:exported="false"
            android:foregroundServiceType="mediaProjection" />
            <!-- use "mediaProjection|microphone" only if mic recording exists -->

        <!-- No <provider>. To share a recording, use ACTION_SEND with the MediaStore content:// URI
             and FLAG_GRANT_READ_URI_PERMISSION, only after an explicit user tap. Never use file:// URIs. -->
    </application>
</manifest>
```

Rules: exactly ONE exported component (`MainActivity`). No `<receiver>` unless required and not exported.
No `debuggable`, no `testOnly`. No `intent-filter` on the service.

`res/xml/data_extraction_rules.xml`:

```xml
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="root"/><exclude domain="file"/><exclude domain="database"/>
        <exclude domain="sharedpref"/><exclude domain="external"/>
    </cloud-backup>
    <device-transfer>
        <exclude domain="root"/><exclude domain="file"/><exclude domain="database"/>
        <exclude domain="sharedpref"/><exclude domain="external"/>
    </device-transfer>
</data-extraction-rules>
```

## 4. Recording flow (secure sequence)

1. User taps **Start** in `MainActivity` (button has `filterTouchesWhenObscured`).
2. Activity calls `MediaProjectionManager.createScreenCaptureIntent()` with `startActivityForResult` / Activity Result API.
3. On `RESULT_OK`, start `RecorderService` with an explicit intent carrying the result code and data Intent, as extras **only for this hand-off**.
4. In `RecorderService.onStartCommand`:
   - Validate: intent non-null, action equals our constant, result data present. Otherwise `stopSelf()`.
   - Call `startForeground(id, notification, FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)` **before** `getMediaProjection()`.
   - `getMediaProjection(resultCode, data)`, then **immediately null out your references to `data`**.
   - Register `MediaProjection.Callback` (handle `onStop`: finalize file, release everything, `stopSelf()`) **before** `createVirtualDisplay`.
   - Create `MediaRecorder`, set sources, configure, `prepare()`, create VirtualDisplay, `start()`.
5. Stop (user taps Stop in notification or app, or `onStop` callback): `stop()` inside try/catch, `release()` recorder, `virtualDisplay.release()`, `projection.stop()`, mark file not pending, `stopForeground`, `stopSelf()`.
6. A token is single use. A second recording repeats step 1.

State machine: `IDLE -> STARTING -> RECORDING -> STOPPING -> IDLE`. Ignore illegal transitions.

Notification requirements: ongoing, visible on lock screen as public-safe text ("Screen recording in progress"),
a **Stop** action using a `PendingIntent` with `FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT` and an **explicit** component.

## 5. Safe storage pattern (no storage permission)

```java
ContentValues v = new ContentValues();
v.put(MediaStore.Video.Media.DISPLAY_NAME, "rec_" + System.currentTimeMillis() + ".mp4");
v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ScreenRec");
v.put(MediaStore.Video.Media.IS_PENDING, 1);
Uri uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
ParcelFileDescriptor pfd = getContentResolver().openFileDescriptor(uri, "w");
recorder.setOutputFile(pfd.getFileDescriptor());
// after a successful stop:
ContentValues done = new ContentValues();
done.put(MediaStore.Video.Media.IS_PENDING, 0);
getContentResolver().update(uri, done, null, null);
// on failure: getContentResolver().delete(uri, null, null);
```

- Check free space before starting; refuse below a threshold (e.g. 200 MB) with a clear message.
- Never write recordings to `cacheDir`, logs or `getExternalStorageDirectory()`.
- Delete orphaned `IS_PENDING=1` rows at next launch.

## 6. Code-level rules

- Validate every incoming `Intent` (action allow-list, expected extras, types). Ignore the rest.
- Use explicit intents only. Never `sendBroadcast` with sensitive data.
- Use `FLAG_IMMUTABLE` on every `PendingIntent` unless mutation is truly required (then document why).
- No static fields holding `Context`, `Activity`, `MediaProjection`, `Intent` data (memory leaks and token leaks).
- No `SharedPreferences` for anything sensitive. Settings (resolution, fps, mic on/off) are fine; keep them non-exported and non-backed-up.
- Resolution/bitrate/fps come from a fixed allow-list; reject any value outside it (avoids OOM and crashes).
- Release every native resource in `finally`. Never leave the mic open.
- Floating control (if any): hide while the system consent dialog is shown, `setFilterTouchesWhenObscured(true)`, no sensitive info in it.
- Show an in-app notice: protected apps record black; local laws may restrict recording other people.
- Strip logging in release via R8:
  ```
  -assumenosideeffects class android.util.Log { public static *** d(...); public static *** v(...); public static *** i(...); }
  ```
- `FLAG_SECURE` on the screen that lists or previews recordings (toggle in settings, default on).

## 6b. Gradle hardening

```gradle
android {
    compileSdk 35            // latest stable at build time
    defaultConfig { minSdk 29; targetSdk 35 }
    buildTypes {
        release {
            minifyEnabled true
            shrinkResources true
            debuggable false
            proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
            signingConfig signingConfigs.release   // from CI secrets, never from the repo
        }
    }
    lint { abortOnError true; checkReleaseBuilds true; warningsAsErrors false }
}
```

- Zero third-party dependencies if possible. If a dependency is truly needed: pin an exact version, justify it in `SECURITY.md`, enable Gradle dependency verification.
- `gradle.properties` must not contain credentials.

## 7. CI security gate (add to the GitHub workflow)

Pin every action to a full commit SHA and use least privilege:

```yaml
permissions:
  contents: read
```

Starter gate script `ci/security_gate.sh` (adjust build-tools version):

```bash
#!/usr/bin/env bash
set -euo pipefail
APK="$1"
AAPT2="$(ls $ANDROID_HOME/build-tools/*/aapt2 | tail -1)"
BADGING="$($AAPT2 dump badging "$APK")"

fail(){ echo "SECURITY GATE FAILED: $1"; exit 1; }

echo "$BADGING" | grep -q "uses-permission: name='android.permission.INTERNET'"            && fail "INTERNET permission present"
echo "$BADGING" | grep -q "application-debuggable"                                           && fail "debuggable build"
echo "$BADGING" | grep -Eq "name='android.permission.(READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|CAMERA|ACCESS_FINE_LOCATION|READ_PHONE_STATE|RECEIVE_BOOT_COMPLETED|REQUEST_INSTALL_PACKAGES)'" && fail "banned permission"

XML="$($AAPT2 dump xmltree --file AndroidManifest.xml "$APK")"
echo "$XML" | grep -q "allowBackup.*=(type 0x12)0xffffffff" && fail "allowBackup is true"
# Exported components: only MainActivity is allowed
EXPORTED=$(echo "$XML" | grep -c "exported.*=(type 0x12)0xffffffff" || true)
[ "$EXPORTED" -le 1 ] || fail "more than one exported component"

echo "Security gate passed"
```

Also run in CI: `./gradlew lintRelease`, `gitleaks detect`, and MobSF static scan (report must have no High findings).
Release job additionally runs `apksigner verify --print-certs` and prints `sha256sum` of the APK for publication.

## 8. Release and distribution checklist

- [ ] Built from a clean tagged commit on a protected branch; GitHub account has 2FA
- [ ] Signed with the release keystore (APK Signature Scheme v2+), keystore only in encrypted CI secret + offline backup
- [ ] `apksigner verify --print-certs app-release.apk` fingerprint recorded in `SECURITY.md`
- [ ] SHA-256 of APK published next to the download
- [ ] One official download location; users warned against other copies
- [ ] `SECURITY.md` includes a private reporting contact and update policy
- [ ] Release notes list any permission change (a new permission = major version + loud notice)
- [ ] Debug APK never shared publicly

## 9. Test matrix (all must pass before release)

| # | Test | Expected |
|---|------|----------|
| 1 | `aapt2 dump badging` | No INTERNET, no banned permissions, not debuggable |
| 2 | `adb shell am start-foreground-service` on our service | Fails (not exported) |
| 3 | Second test app tries to read recordings | Denied |
| 4 | Record, kill UI, attempt new capture without prompt | Impossible |
| 5 | Reboot device | Nothing starts or records |
| 6 | Deny notification permission | App warns clearly; still stoppable |
| 7 | Record banking/secure app | Black frames, notice shown |
| 8 | Android 14/15: choose single-app capture, rotate | No crash; file valid |
| 9 | Stop instantly after start; mash Start/Stop | No crash, no corrupt/orphan file |
| 10 | Fill storage during recording | Graceful stop and message |
| 11 | `adb backup` / cloud backup | No recordings or prefs |
| 12 | Overlay app above Start/Stop | Touches ignored |
| 13 | Fuzz service with bad intents | No crash, no recording |
| 14 | Mic off by default; record with mic, then stop | Mic indicator disappears on stop |
| 15 | Decompile release with jadx | No secrets, no URLs, logs stripped |
| 16 | Re-sign modified APK | Fingerprint differs from published one |
| 17 | `gitleaks`, Lint, MobSF | No high-severity findings |

## 10. How the AI should work

1. Generate the project respecting sections 1-6b.
2. Add `ci/security_gate.sh` and wire it into the workflow before the upload-artifact step.
3. Create `SECURITY.md` listing: permissions with a one-line reason each, any exceptions, signing fingerprint placeholder, reporting contact placeholder.
4. After generating code, re-read the Absolute rules and grep the output for banned APIs (`INTERNET`, `WebView`, `Runtime.exec`, `getExternalStorageDirectory`, `MODE_WORLD_READABLE`, `exported="true"`, `Log.`).
5. If the platform cannot compile the code, say so plainly and mark the project **untested**; never claim it is "fully secure".
6. When a requested feature conflicts with these rules (hidden mode, boot start, remote control, call recording, network upload), refuse that feature and explain why.

## 11. Definition of done

The app records only after an explicit user action and system consent, is always visibly recording,
stores files only where other apps cannot read them, has no network capability, exposes no entry point
to other apps, passes the CI gate, and ships with a verifiable signature and hash.
