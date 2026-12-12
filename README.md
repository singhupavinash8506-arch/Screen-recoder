# Master Screen Recorder

An offline, private screen recorder for Android 5.0 to Android 17 (API 21-37).
Kotlin, Android framework only (no third-party libraries), about 150 KB.

> **Status: UNTESTED on devices.** The code compiles, passes Android Lint (with security checks
> as errors), the security gate in `ci/security_gate.sh`, a jadx decompile review and a gitleaks
> scan. It has not been run on a phone or emulator yet. Please test it on your devices before
> you rely on it, and report problems.

## What it does

- Record the screen: start, stop, pause/resume (Android 7+), 3-2-1 countdown, auto-stop timer.
- Resolution (Auto, 1440p, 1080p, 720p, 480p), 24/30/60 fps and bitrate, all filtered by what
  the phone's encoder supports. H.264 by default, H.265 with automatic fallback. Light mode
  preset (720p, 30 fps, 4 Mbps) for weak phones.
- Audio: none (default), microphone, or internal audio from apps and games (Android 10+).
  Phone-call audio is never recorded; recordings with audio pause during calls.
- Controls: notification with Pause/Resume/Stop/Screenshot, optional floating bubble,
  shake to stop, launcher shortcuts (long-press the icon).
- Library: thumbnails, built-in player (seek, speed, full screen), rename, delete,
  multi-select, share (Android 10+), export (Android 5-9), lossless trim, screenshots.
- Material 3 look with dynamic colour on Android 12+, light/dark/system theme, true black,
  TalkBack labels, respects "remove animations", edge-to-edge, tablets and foldables.
- Handles screen lock, calls, rotation, low storage, low battery, overheating (Android 10+),
  the user stopping capture from the system, and Android 14/15 single-app capture.

What it deliberately does not do: hidden mode, boot start, remote control, cloud upload,
accounts, ads, analytics, call recording, bypassing protected (`FLAG_SECURE`) apps,
accessibility tricks. See [SECURITY.md](SECURITY.md).

## Version support

| Android | API | Behaviour |
|---------|-----|-----------|
| 5.0 - 6.0 | 21-23 | Recording, mic, trim, screenshots. No pause (button hidden). Files kept privately in the app; use Export |
| 7.0 - 9 | 24-28 | Adds pause/resume, H.265, launcher shortcuts (7.1+). Files private in the app |
| 10 | 29 | MediaStore storage (Movies/ScreenRec), share, internal audio, thermal monitoring |
| 11 - 13 | 30-33 | Dynamic colour (12+), notification permission prompt (13+) |
| 14 - 17 | 34-37 | Foreground-service types, single-app capture, capture ends on screen lock (15+) |

## Build on your phone with GitHub Actions (no PC needed)

1. **Get the code into your GitHub repository.** Either use the branch pushed for you, or
   upload the project zip: on github.com open your repository, tap *Add file > Upload files*,
   and upload the extracted folders and files (keep the folder structure, including the hidden
   `.github` folder and `gradlew`). If the upload page drops hidden folders, create
   `.github/workflows/android.yml` with *Add file > Create new file* and paste its content.
2. **(Recommended) Add a release signing key.** Without it, CI still builds, but signs with a
   throw-away key ("test-signed"), and you must uninstall before installing a newer build.
   To create a key on the phone, install Termux and run:
   ```bash
   pkg install openjdk-17
   keytool -genkeypair -v -keystore release.p12 -storetype PKCS12 -alias msr \
     -keyalg RSA -keysize 4096 -validity 10000
   base64 -w0 release.p12 > release.b64
   ```
   Keep `release.p12` and its password safe and backed up offline; you need the same key for
   every update. In GitHub open *Settings > Secrets and variables > Actions > New repository
   secret* and add:
   - `MSR_KEYSTORE_BASE64`: the full content of `release.b64`
   - `MSR_KEYSTORE_PASSWORD`: the keystore password
   - `MSR_KEY_ALIAS`: `msr`
   - `MSR_KEY_PASSWORD`: the key password (the same as the keystore password for PKCS12)
3. **Run the build.** Open the *Actions* tab, choose *Android build*, tap *Run workflow*
   (pushes also start it). It takes about 5-10 minutes.
4. **Download the APK.** Open the finished run. Under *Artifacts*, download
   `MasterScreenRecorder-...` (a zip; on the mobile site you may need *Desktop site* to see the
   artifacts list). The run summary shows the APK SHA-256 and signing certificate.
5. **Install.** Open the zip in your Files app and extract it, then tap the `.apk`. Allow
   *Install unknown apps* for the Files app when Android asks, then tap *Install*. If Play
   Protect warns about an unknown developer, choose *More details > Install anyway* (this is
   expected for self-built apps).
6. **Check it.** In the app, *Settings > About* shows the signing certificate SHA-256 and the
   APK SHA-256. They should match the values in the run summary.

## Build on a computer

Requirements: JDK 17, Android SDK with `platforms;android-37.0` and `build-tools;37.0.0`.

```bash
./gradlew assembleRelease lintRelease           # unsigned release APK + lint
bash ci/sign_apk.sh                             # signs (test key unless MSR_* env vars are set)
bash ci/security_gate.sh dist/*.apk             # security gate
```

Gradle dependency verification is on (`gradle/verification-metadata.xml`, generated on Linux).
On macOS or Windows the AAPT2 artifact differs; add it with
`./gradlew --write-verification-metadata sha256 help`, then review the diff before committing.

## Project layout

```
app/src/main/java/com/master/screenrecorder/
  Compat.kt                  every Android-version check lives here
  settings/AppSettings.kt    allow-listed settings
  recorder/RecorderService   foreground service + state machine (IDLE/STARTING/RECORDING/STOPPING)
  recorder/MediaRecorderEngine  default pipeline (video + optional mic)
  recorder/CodecEngine       internal-audio pipeline (MediaCodec + AudioRecord + MediaMuxer, Android 10+)
  recorder/Capabilities      encoder capability probe (MediaCodecList / CamcorderProfile)
  recorder/Bubble, ShakeDetector, RecordingConfig, RecorderState
  storage/Storage            MediaStore (IS_PENDING) or private storage, listing, thumbnails, share/export
  storage/Trimmer            lossless trim (MediaExtractor + MediaMuxer)
  ui/                        Main, Onboarding, Settings, Library, Player, Trim, Help, Screenshot trampoline
ci/security_gate.sh          APK security gate (permissions, exported components, debuggable, code scan)
ci/sign_apk.sh               apksigner signing from CI secrets
.github/workflows/android.yml  CI: build, lint, gitleaks, sign, gate, SHA-256, artifact
docs/                        feature plan, threat model, build rules
```

## Known limitations

- Untested on real devices (see status above).
- The floating controls show as a black area in the video when "hide from recording" is on.
- Taking a screenshot during recording freezes the video for about 0.1 s.
- No Quick Settings tile (security rule: one exported component).
- On Android 5-9, recordings live inside the app; uninstalling the app deletes them. Export first.
- Rotating during a recording keeps the original frame size; the picture is letterboxed.
- Internal audio does not mix in the microphone (planned for V2). Some apps block capture.
- Recordings with audio pause during any call or VoIP session (for example voice chat in games).
- A recording killed by the system (process death) cannot be recovered; the partial file is
  deleted at next launch.
- After reinstalling, Android 10+ no longer lists recordings made by the old install in the app
  (they stay in your gallery), because apps only see their own MediaStore files without a
  storage permission.
