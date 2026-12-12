# Screen Recorder APK - Security Threat Model (Red Team + Blue Team)

Audience: an AI coding assistant and human reviewers building an offline Android screen recorder.
Companion file: `SECURITY_BUILD_RULES_FOR_AI.md` (the MUST / MUST NOT rules and code).

> Honest scope note: no app is "100% foolproof". A rooted or already-compromised phone,
> a malicious OS, or a user who is tricked into installing a fake copy can defeat any app.
> The goal here is to remove every realistic attack we control, make the rest hard,
> and make any remaining abuse visible to the user.

---

## 1. What we protect (assets)

| ID | Asset | Why it matters |
|----|-------|----------------|
| A1 | Recorded video files | Can contain passwords, OTPs, bank screens, private chats |
| A2 | Microphone audio (if enabled) | Private conversations |
| A3 | The ability to START recording | If an attacker can trigger it, the app becomes spyware |
| A4 | MediaProjection permission token | Grants screen capture; must never be reusable or leakable |
| A5 | App integrity (the APK itself) | A tampered copy can steal everything above |
| A6 | User trust and consent | Recording must always be visible, deliberate and stoppable |
| A7 | Build and signing pipeline | A hacked pipeline ships malware under our name |
| A8 | Device resources (storage, battery) | Denial of service is also an attack |

## 2. Attacker types

1. **Malicious app on the same phone** - the most common real-world threat.
2. **Person with brief physical access** (partner, colleague) - wants to install or hide a recorder (stalkerware).
3. **Remote attacker via a fake or trojanized APK** - repackaged copy shared on Telegram, forums, "mod" sites.
4. **Supply-chain attacker** - poisoned library, GitHub Action or compromised maintainer account.
5. **Curious reverse engineer** - decompiles the APK to find secrets or bypass checks.
6. **Social engineer** - tricks the user into approving prompts.

## 3. Trust boundaries

- Our app <-> other apps (intents, files, overlays, clipboard)
- Our app <-> Android system (MediaProjection prompt, notifications, MediaStore)
- Our app <-> storage (videos, prefs, logs, backups)
- Our repo <-> build server <-> user download link

The app has **no network access by design**. That single decision removes the entire
"upload the recordings to a server" class of attacks. Never weaken it.

---

## 4. Threat register

Severity: **CRITICAL** (spyware / data theft), **HIGH**, **MEDIUM**, **LOW**.
Each row: attack idea (red team) -> defence (blue team) -> how to test.

### 4.1 Unauthorized or hidden recording (the core risk)

| ID | Sev | Attack (red) | Defence (blue) | Test |
|----|-----|--------------|----------------|------|
| T-01 | CRITICAL | Another app sends an intent to our service/activity to start recording silently | Only launcher activity exported. Service `exported="false"`. No custom intent-filters. Recording starts only from a user tap inside our own UI | `drozer`/`adb shell am startservice` from shell must fail with permission denial |
| T-02 | CRITICAL | Attacker reuses a saved MediaProjection result Intent to start capture without the prompt | NEVER store the result Intent or token (not in prefs, static fields, files, saved state). One recording = one fresh system consent. Android 14+ already blocks token reuse; do not rely on that alone | Code review grep for `resultData`/`Intent` stored in fields that outlive the service |
| T-03 | CRITICAL | Stalkerware mode: hidden icon, silent boot-start, no notification | No hide-icon feature. No `RECEIVE_BOOT_COMPLETED`. No auto-start. Persistent foreground notification with a Stop action that cannot be disabled. No remote trigger of any kind | Reboot test: app must not record or start anything |
| T-04 | HIGH | Notification suppressed so user cannot see recording | Use foreground service with ongoing notification, high-visibility channel. If notification permission is denied the service still shows the system chip, but the app must tell the user clearly | Deny POST_NOTIFICATIONS, record, confirm warning UI |
| T-05 | HIGH | Social engineering: fake overlay covers the system "Start recording" prompt so user taps the wrong thing | Android hides overlays on system permission dialogs; our own floating button must hide itself while the prompt is shown. Never use text that pressures the user | Manual test on Android 10-15 |
| T-06 | HIGH | Accessibility abuse to click "Start now" automatically | Do not use or request AccessibilityService. Document that the prompt is human-only | Manifest check: no accessibility service |

### 4.2 Data at rest (videos, audio, metadata)

| ID | Sev | Attack | Defence | Test |
|----|-----|--------|---------|------|
| T-10 | CRITICAL | Other apps read recordings from world-readable storage | Save through `MediaStore` (scoped storage) or app-specific dir. No `WRITE_EXTERNAL_STORAGE`/`MANAGE_EXTERNAL_STORAGE`. No `file://` URIs. No `chmod 777` style tricks | Try reading file from a second test app without permission |
| T-11 | HIGH | Recordings leak via cloud backup or `adb backup` | `allowBackup="false"`, `dataExtractionRules` excluding everything, `fullBackupContent="false"` | `adb backup` produces empty archive |
| T-12 | HIGH | Sharing a recording exposes more than intended | Share only the MediaStore `content://` URI via `ACTION_SEND` with a temporary read grant (`FLAG_GRANT_READ_URI_PERMISSION`) after an explicit user tap. No `file://`, no custom provider (a provider would also add an androidx dependency) | Grep: no `file://`, no `<provider>` |
| T-13 | MEDIUM | Partial / orphan files left after crash contain sensitive frames | Write with `IS_PENDING=1`; on failure delete the pending row; cleanup on next launch | Kill process mid-recording, check storage |
| T-14 | MEDIUM | Thumbnails/recents screenshot of our recordings list reveals private video | `FLAG_SECURE` on the screen that lists/plays recordings (optional toggle) | Recents screen shows blank |
| T-15 | MEDIUM | Logs contain filenames, content or paths | No sensitive logging in release. Strip `Log.*` with R8 rules. Never log URIs of recordings | `adb logcat` during use |
| T-16 | LOW | Clipboard, keyboard cache or screenshots of our UI leak titles | Do not copy file names to clipboard; use `inputType` that avoids learning for rename fields | Manual |
| T-17 | MEDIUM | Recording a screen that uses `FLAG_SECURE` (banking, DRM) | Android blanks those frames. **Never try to bypass this**. Show the user a notice that protected apps record black | Record a banking app, expect black |

### 4.3 Components, intents and IPC

| ID | Sev | Attack | Defence | Test |
|----|-----|--------|---------|------|
| T-20 | HIGH | Exported components reachable by any app | Every `<service>`, `<receiver>`, `<provider>` is `exported="false"` unless there is a written reason. Only `MainActivity` exported | `aapt2 dump` shows exactly one exported activity |
| T-21 | HIGH | Intent spoofing: malicious extras crash or steer the service | Use explicit intents. Validate `action` against an allow-list, reject nulls and unknown extras, never `getParcelableExtra` of arbitrary classes | Fuzz with `adb shell am` and junk extras |
| T-22 | HIGH | PendingIntent hijack (notification Stop button) | `FLAG_IMMUTABLE`, explicit component, no empty base Intent | Lint rule `UnsafeImplicitIntentLaunch` clean |
| T-23 | MEDIUM | Task hijacking / StrandHogg style spoof | `android:taskAffinity=""`, `launchMode` `singleTask` or default, `targetSdk` current | Manifest review |
| T-24 | MEDIUM | Tapjacking on our buttons (Start/Stop) | `filterTouchesWhenObscured="true"` on critical buttons, `setFilterTouchesWhenObscured(true)` on the floating control | Test with an overlay app |
| T-25 | LOW | Deep links / custom schemes abused | Do not register any. No `BROWSABLE` filters | Manifest review |
| T-26 | MEDIUM | WebView RCE / JS injection | No WebView at all. No HTML rendering of user content | grep `WebView` returns nothing |

### 4.4 Permissions and platform behaviour

| ID | Sev | Attack | Defence | Test |
|----|-----|--------|---------|------|
| T-30 | HIGH | Over-privileged app, bigger blast radius | Minimal permission list (see rules file). **No `INTERNET`**, no contacts, SMS, location, camera, phone-state | CI fails if a banned permission appears |
| T-31 | MEDIUM | Microphone left on after stop | Release `MediaRecorder` in `finally`; stop audio when projection stops; microphone only when user ticked it for this session | Record, stop, confirm mic indicator disappears |
| T-32 | MEDIUM | Foreground service type missing -> crash or silent failure on Android 14+ | `foregroundServiceType="mediaProjection"` (add `microphone` only if mic used) and call `startForeground` BEFORE obtaining the projection | Test on Android 10, 12, 13, 14, 15 |
| T-33 | MEDIUM | Android 14/15 user picks "single app" or partial capture, app mis-handles it | Register `MediaProjection.Callback` before creating the virtual display; handle `onStop`, `onCapturedContentResize/Visibility`; never assume full screen | Pick single-app capture and rotate |
| T-34 | MEDIUM | Target SDK too old -> misses OS security hardening | `targetSdk` = latest stable; `minSdk` = 29 | Gradle check |

### 4.5 Reverse engineering and tampering

| ID | Sev | Attack | Defence | Test |
|----|-----|--------|---------|------|
| T-40 | HIGH | Attacker decompiles, injects spyware, re-signs, redistributes | Cannot be fully prevented offline. Mitigate: sign releases with our key, publish APK SHA-256 and signing-cert fingerprint, tell users to verify, distribute only from one official URL | `apksigner verify --print-certs` matches published fingerprint |
| T-41 | MEDIUM | Secrets in code (keys, tokens) | There are no secrets. Do not add any. `gitleaks` in CI | CI scan clean |
| T-42 | MEDIUM | Debuggable build shipped (attach debugger, read memory) | Release: `debuggable false`, `testOnly` absent. Debug builds never distributed | `aapt2 dump badging` shows no `application-debuggable` |
| T-43 | LOW | Easy reading of logic | R8 `minifyEnabled true` + `shrinkResources true`. Remember this is obfuscation, not security | Decompile with `jadx` and inspect |
| T-44 | LOW | Runtime hooking (Frida) on rooted phone | Out of scope; do not store anything that hooking would reveal. Optional: detect `debuggable` environment and warn | Manual |

### 4.6 Supply chain and build pipeline

| ID | Sev | Attack | Defence | Test |
|----|-----|--------|---------|------|
| T-50 | HIGH | Malicious dependency update | Almost zero third-party libraries. Pin exact versions. Enable Gradle dependency verification (`gradle/verification-metadata.xml`). Review every new dependency | `gradle dependencies` list is tiny |
| T-51 | HIGH | Compromised GitHub Action | Pin each action to a full commit SHA, not a tag. Workflow `permissions: contents: read` | Workflow review |
| T-52 | HIGH | Stolen keystore / account takeover | Keystore never in repo. Store as encrypted CI secret. 2FA on GitHub account. Protected main branch | Repo scan for `.jks`/`.keystore` |
| T-53 | MEDIUM | Tampered download between build and user | Publish SHA-256 next to the APK. Prefer GitHub Releases over random mirrors | Hash matches |
| T-54 | MEDIUM | Wrapper JAR / build script tampering | Verify `gradle-wrapper.jar` checksum or use the setup-gradle action as in our workflow | CI |

### 4.7 Availability and robustness (DoS counts)

| ID | Sev | Attack / failure | Defence | Test |
|----|-----|------------------|---------|------|
| T-60 | MEDIUM | Storage fills, recording corrupts | Check free space before start; stop gracefully below a threshold; show clear message | Fill storage test |
| T-61 | MEDIUM | Thermal / battery drain makes phone unusable | Sensible default bitrate, 30 fps default; stop on low battery option | Long recording |
| T-62 | MEDIUM | Crash in `MediaRecorder.stop()` loses whole file | Wrap in try/catch, always `release()`, keep partial file valid when possible | Stop immediately after start |
| T-63 | LOW | Rapid start/stop races | State machine (IDLE, STARTING, RECORDING, STOPPING), ignore illegal transitions | Mash buttons |
| T-64 | LOW | Another app steals audio focus / capture slot | Handle errors, notify the user, never retry silently in a loop | Manual |

### 4.8 Privacy and legal

| ID | Sev | Issue | Defence |
|----|-----|-------|---------|
| T-70 | HIGH | Recording other people's calls / calls are legally restricted in many places | Do not capture call audio. Show a one-line notice about local recording laws. No "call recorder" feature |
| T-71 | MEDIUM | App collects analytics | None. No analytics, ads, crash-reporting SDKs |
| T-72 | MEDIUM | Misleading store/description | Describe exactly what it does; state that it is offline and records only after user consent |

---

## 5. Red-team playbook (how we attack our own app before others do)

Run these against every release candidate:

1. **Static review**: unzip APK, `aapt2 dump badging`, `aapt2 dump xmltree AndroidManifest.xml`. List permissions and exported components. Anything unexpected = fail.
2. **Decompile**: `jadx` the release APK. Search for URLs, keys, `Runtime.exec`, `WebView`, `getExternalStorage`, `MODE_WORLD_READABLE`, `setAccessible`, hard-coded paths.
3. **Component probing**: from a second test app and from `adb shell`, try to start every service, receiver and activity. Expected: only the launcher works, and it never starts recording by itself.
4. **Token reuse attempt**: record once, kill UI, try to start a second capture without a prompt. Expected: impossible.
5. **Storage snooping**: from a second app without storage permission, try to list/read recordings. Expected: denied.
6. **Backup extraction**: `adb backup` and Android cloud backup. Expected: no recordings, no prefs of value.
7. **Overlay / tapjack test**: run an overlay-drawing app above our Start/Stop UI. Expected: touches ignored.
8. **Intent fuzzing**: send malformed actions/extras. Expected: no crash, no recording.
9. **Reboot / background / force-stop**: Expected: nothing runs or restarts silently.
10. **Repackage test**: modify, re-sign with another key. Expected: our published fingerprint no longer matches (user-side verification story works).
11. **Dependency / CI attack**: simulate a bad dependency version bump and an unpinned action. Expected: CI rejects or pins prevent it.
12. **Abuse-as-stalkerware review**: can the app be hidden, auto-started, remote-controlled or made silent? Expected: no to all.

## 6. Blue-team controls (continuous defence)

- **Prevent**: minimal permissions, no network, non-exported components, scoped storage, immutable PendingIntents, current targetSdk.
- **Detect**: CI security gate (see rules file), Android Lint with security checks enabled, MobSF static scan, `gitleaks`, dependency verification failures break the build.
- **Respond**: `SECURITY.md` with a private contact; versioned releases with changelog; ability to publish a fixed APK quickly and revoke the old link; publish new SHA-256.
- **Recover**: keystore backup offline; documented key-rotation plan (note: Android requires the same key for updates, so protect it).
- **Transparency**: persistent notification, visible Stop, on-screen notice about protected content.

## 7. Recommended scanning tools

| Purpose | Tool |
|---------|------|
| Static analysis of APK | MobSF, `jadx`, `apkanalyzer`, `aapt2` |
| Component / IPC probing | `drozer`, `adb shell am/pm/dumpsys` |
| Dynamic testing (red team) | Frida, objection (on a test device only) |
| Secrets | gitleaks, trufflehog |
| Dependencies | OWASP Dependency-Check, Gradle dependency verification |
| Code rules | Android Lint (security), semgrep mobile rules |
| Standards to follow | OWASP MASVS and MASTG |
| Signature | `apksigner verify --print-certs` |

## 8. Residual risks we accept (be honest with users)

- A rooted or malware-infected phone can read the screen directly; nothing we do helps.
- A user who installs a fake copy from an untrusted site is exposed. Our only defence is a single official link plus published hash and certificate fingerprint.
- Screen content the user records may be sensitive; protecting the saved file after the user shares it is outside our control.
- Obfuscation slows reverse engineering but cannot stop it.
