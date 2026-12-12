# Security policy: Master Screen Recorder

> **Status: UNTESTED on real devices.** The project compiles, passes Android Lint (security
> checks set to errors), the CI security gate and a gitleaks scan. It has **not** been run on a
> phone or emulator. Nothing here claims the app is "fully secure". See
> [docs/SECURITY_THREAT_MODEL.md](docs/SECURITY_THREAT_MODEL.md) for the threat model and
> [docs/SECURITY_BUILD_RULES_FOR_AI.md](docs/SECURITY_BUILD_RULES_FOR_AI.md) for the rules this
> code follows.

## Reporting a vulnerability

- Contact: **`<security contact e-mail or GitHub private advisory link: TO BE FILLED IN>`**
- Please report privately (GitHub: *Security > Report a vulnerability*). Do not open a public issue.
- We aim to acknowledge within 7 days and ship a fixed APK as soon as possible. Every fixed
  release gets a new version number, a changelog entry and a newly published SHA-256.

## Official build and how to verify it

Only APKs from this repository's GitHub Releases (or its Actions artifacts) are official.

| Item | Value |
|------|-------|
| Package name | `com.master.screenrecorder` |
| Signing certificate SHA-256 | **`<fill in after the first release build: printed by CI>`** |
| APK SHA-256 | Published next to each release (CI writes `*.sha256`) |

Verify a download:

```bash
apksigner verify --print-certs MasterScreenRecorder-<version>-release.apk   # compare the certificate SHA-256
sha256sum MasterScreenRecorder-<version>-release.apk                        # compare with the published value
```

The app also shows its own signing-certificate SHA-256 and APK SHA-256 in
*Settings > About*. If they differ from the published values, the copy was modified: uninstall it.

APKs named `*-test-signed.apk` are built with a throw-away key when signing secrets are not
configured. They are for testing only and are never official releases.

## Permissions (exact list in the manifest)

| Permission | Why | When requested |
|------------|-----|----------------|
| `FOREGROUND_SERVICE` | Recording runs as a visible foreground service | Install time |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Required service type for screen capture (Android 14+) | Install time |
| `POST_NOTIFICATIONS` | Shows the "recording in progress" notification with Stop (Android 13+) | First recording, once |
| `RECORD_AUDIO` | Microphone, or internal audio (Android requires it for playback capture too) | Only when the user turns audio on |
| `FOREGROUND_SERVICE_MICROPHONE` | Required service type while audio is recorded (Android 14+) | Install time (used only with audio on) |
| `SYSTEM_ALERT_WINDOW` | Optional floating controls | Only when the user enables them |

Not requested, and blocked by the CI gate: `INTERNET`, `ACCESS_NETWORK_STATE`, any storage or
media-read permission, camera, location, phone state, call log, contacts, SMS, boot completed,
install packages, query all packages, accessibility, device admin, exact alarms, battery-exemption.

## Hardening summary

| Threat | Control | Where |
|--------|---------|-------|
| T-01 other app starts recording | Only `MainActivity` exported; service `exported=false`, no intent filters; recording only after a tap on our Record button + fresh system consent | `AndroidManifest.xml`, `MainActivity`, `RecorderService.isValid` |
| T-02 token reuse | Consent result read into a local, used once for `getMediaProjection`, then dropped; never stored in fields, prefs, files or saved state | `RecorderService.handleStart`, `MainActivity.onActivityResult` |
| T-03 stalkerware | No hide-icon, no boot receiver, no auto start, `START_NOT_STICKY`, persistent notification that is re-posted if swiped away (Android 14+) | `RecorderService` |
| T-04 hidden notification | Banner in the app when notifications are denied; in-app, bubble and system-chip stop paths remain | `MainActivity.refreshBanner` |
| T-05 overlay over consent | The floating controls exist only while recording, so they are never shown over the consent dialog | `Bubble`, `RecorderService.startMonitors` |
| T-06/T-26 accessibility, WebView | Not used; CI gate scans the dex | `ci/security_gate.sh` |
| T-10 other apps read files | Android 10+: MediaStore rows owned by the app (no storage permission). Android 5-9: app-private internal storage | `Storage` |
| T-11 backup | `allowBackup=false`, `fullBackupContent=false`, extraction rules exclude every domain | manifest, `res/xml/data_extraction_rules.xml` |
| T-12 sharing | `ACTION_SEND` with the MediaStore `content://` URI and `FLAG_GRANT_READ_URI_PERMISSION`, only after a tap. No provider, no `file://` | `Storage.shareIntent`, `MediaActions` |
| T-13 partial files | `IS_PENDING=1` while writing; failed/too-short recordings deleted; orphan cleanup at launch | `Storage.OutputTarget`, `Storage.cleanupOrphans` |
| T-14 recents preview | `FLAG_SECURE` (and `setRecentsScreenshotEnabled(false)` on 13+) on library, player and trim; default on | `Compat.setSecure`, `AppSettings.libraryLock` |
| T-15 logs | No `android.util.Log` calls in the code; R8 strips any `Log.*` in release | `proguard-rules.pro` |
| T-16 keyboard learning | Rename field: no suggestions, `IME_FLAG_NO_PERSONALIZED_LEARNING` (8.0+) | `MediaActions.rename` |
| T-17 `FLAG_SECURE` content | Never bypassed; notice on the main screen, onboarding and settings | `strings.xml` |
| T-21 intent spoofing | Explicit component check, action allow-list, no data/categories, extras allow-list, typed `getParcelableExtra` | `RecorderService.isValid`, `Storage.getItem` |
| T-22 PendingIntent hijack | Explicit components, `FLAG_IMMUTABLE` (6.0+) | `Compat.immutableFlags` |
| T-23 task hijacking | `taskAffinity=""`, `singleTask` launcher, current targetSdk | manifest |
| T-24 tapjacking | `filterTouchesWhenObscured` on Record, Pause and the floating controls; the user is told when a tap was blocked | `RecordButton`, `Bubble` |
| T-31 mic left on | Recorder released in `finally`; mic only when chosen for this session | `RecorderService.finishRecording` |
| T-32/T-33 Android 14/15 | `startForeground` with the right type before `getMediaProjection`; callback registered before the VirtualDisplay; `onStop`, content resize and visibility handled | `RecorderService` |
| T-41/T-52 secrets | None in the repo; `.gitignore` blocks keystores; gitleaks in CI; keystore only from CI secrets | `.github/workflows/android.yml`, `ci/sign_apk.sh` |
| T-42/T-43 debuggable, RE | Release: not debuggable, R8 minify + resource shrink; gate fails on debuggable/testOnly | `app/build.gradle.kts`, gate |
| T-50/T-54 supply chain | No third-party libraries; Gradle dependency verification (SHA-256); wrapper JAR validated; wrapper distribution SHA-256 pinned | `gradle/verification-metadata.xml`, `gradle-wrapper.properties` |
| T-51 compromised Actions | Every action pinned to a full commit SHA; `permissions: contents: read` | workflow |
| T-60..T-64 robustness | Free-space checks (200 MB to start, 100 MB during), max-file limit, low-battery stop, thermal warn/stop, state machine on one worker thread, `stop()` in try/catch | `RecorderService`, `RecordingConfig` |
| T-70 calls | Call audio sources are never used; recordings with audio pause (or stop on Android 5-6) while a call is active | `RecorderService.tick` |

## Exceptions to the rules file (owner decisions, documented here as required)

1. **`minSdk 21` instead of 29.** Requested by the owner to support old phones. Consequences:
   on Android 5-9 recordings are stored in app-private internal storage (not MediaStore);
   sharing there is replaced by *Export* through the system file picker; APKs carry a v1 (JAR)
   signature in addition to v2/v3 because Android 5-6 need it; `FLAG_IMMUTABLE` does not exist
   on Android 5.x, so PendingIntents there rely on explicit components only.
2. **`RECORD_AUDIO` for internal audio.** Android requires it for `AudioPlaybackCapture`, even
   though no microphone is used in that mode.
3. **Kotlin standard library.** The only runtime library. AGP adds it automatically for Kotlin
   sources (JetBrains, Apache 2.0). It is shrunk by R8 and covered by dependency verification.
4. **Signing outside Gradle.** Instead of a Gradle `signingConfig`, CI signs the unsigned
   release APK with `apksigner`. The keystore never touches the Gradle build.
5. **Test-signed CI builds.** When signing secrets are missing, CI signs with a key generated in
   the job and discarded. The artifact name contains `test-signed`.

## Features changed or refused because a security rule won

| Requested | What was built | Rule |
|-----------|----------------|------|
| Quick Settings tile | **Not included.** A `TileService` must be exported (protected by `BIND_QUICK_SETTINGS_TILE`), which makes a second exported component | "Exactly one exported component" |
| Launcher shortcut "Record now" | The shortcut opens the main screen and highlights Record. The user must still tap Record and approve the system dialog | "Recording starts only from a user tap in our own UI plus a fresh consent" |
| Floating bubble hidden from the recording | The bubble window uses `FLAG_SECURE`, so Android leaves it out of captured frames: it shows as a **black area** in the video. No public API makes an overlay invisible to MediaProjection, and private flags are not used | "No reflection tricks / bypasses" |
| Share on Android 5-9 | Not possible without a `ContentProvider` or `file://` URI. *Export* (system file picker) instead | "No provider, no file://" |
| Screenshot when not recording | Only available during a recording; a separate screenshot would need its own consent | "Fresh consent per capture" |
| Recording audio during VoIP calls | Recordings with audio pause while Android reports a call or VoIP session (`MODE_IN_CALL` / `MODE_IN_COMMUNICATION` / ringing) | "Never record call audio" |

## Residual risks (accepted)

- A rooted or compromised phone can read the screen and files directly.
- A repackaged copy from an unofficial site is outside our control; users must verify the
  certificate and hash.
- Once a user shares a recording, its protection is up to the receiving app.
- R8 obfuscation slows reverse engineering but does not stop it.
- MobSF was **not** run (it needs a separate server). Run it on each release candidate.

## Key management

- Create the release keystore once, offline. Keep an offline backup: Android requires the same
  key for every update.
- Store it only as the `MSR_KEYSTORE_BASE64` / `MSR_KEYSTORE_PASSWORD` / `MSR_KEY_ALIAS` /
  `MSR_KEY_PASSWORD` repository secrets. Enable 2FA on the GitHub account and protect `main`.
- A new permission in a release means a major version bump and a clear note in the release notes.
