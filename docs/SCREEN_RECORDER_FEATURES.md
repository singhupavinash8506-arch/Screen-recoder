# Master Screen Recorder - Feature Plan

Goal: a modern, smooth, offline, private screen recorder that works on old and new Android phones.
Read together with `SECURITY_THREAT_MODEL.md` and `SECURITY_BUILD_RULES_FOR_AI.md`.
Where a feature below conflicts with a security rule, the security rule wins.

Legend: **[MVP]** first release, **[V1.1]** next, **[V2]** later, **[OPT]** optional, needs an extra permission and is off by default.

---

## 1. Core recording

| Feature | Details | Tier |
|---------|---------|------|
| Start / Stop / Pause / Resume | Pause uses `MediaRecorder.pause()` on Android 7+. On Android 5-6, stop and join segments, or hide the button | MVP |
| Resolution | Auto (native), 1440p, 1080p, 720p, 480p. List is filtered by what the phone's encoder supports | MVP |
| Frame rate | 24, 30, 60 fps. 60 shown only if the encoder supports it | MVP |
| Bitrate | Auto (smart default per resolution), or manual 1-40 Mbps from a fixed allow-list | MVP |
| Orientation | Auto-follow, lock portrait, lock landscape. Handle rotation without breaking the file | MVP |
| Video codec | H.264 default. H.265 (HEVC) option for smaller files, with automatic fallback if unsupported | V1.1 |
| Countdown | 3-2-1 before recording starts so the first frame is clean (off / 3 / 5 sec) | MVP |
| Auto-stop | Timer (e.g. 5/10/30 min), low-storage stop, low-battery stop | V1.1 |
| Single-app / partial capture | Android 14+ lets the user pick one app; handle it gracefully | MVP |
| Screenshot | Capture a still from the floating button or notification | V1.1 |
| GIF export | Turn a short clip into a GIF (local, no network) | V2 |

## 2. Audio

| Feature | Details | Tier |
|---------|---------|------|
| No audio | Default. Needs no microphone permission | MVP |
| Microphone | Runtime permission, asked only when the user turns it on. Clear indicator while active | MVP |
| Internal / system audio | Android 10+ only (`AudioPlaybackCapture`). Some apps block it. Explain this in the UI | V1.1 |
| Mic + internal mix | Android 10+, with separate volume sliders | V2 |
| Never record call audio | Hard rule from the security file | MVP |

## 3. Controls that feel instant

| Feature | Details | Tier |
|---------|---------|------|
| Notification controls | Pause / Resume / Stop buttons, always visible, immutable PendingIntents | MVP |
| Quick Settings tile | One-tap start from the pull-down panel (Android 7+) | MVP |
| Floating bubble | Draggable, snaps to edges, fades when idle, expands to Pause / Stop / Screenshot. Needs the "display over apps" permission, so it is optional | V1.1 |
| Hide bubble from recording | The bubble is hidden or excluded so it does not appear in the video | V1.1 |
| Shake to stop | Uses the accelerometer, no permission. Sensitivity setting | V1.1 |
| Home-screen widget | Start/Stop widget | V2 |
| Launcher shortcut | Long-press app icon -> Record now | V1.1 |

## 4. Smooth, modern UI

- Material 3 design, **dynamic colour** (Material You) on Android 12+, a clean fixed palette on older versions.
- Light, dark and "follow system" themes. True-black option for OLED.
- One main screen: big Record button, quick toggles (audio, resolution, countdown), a recent-recordings strip.
- Smooth animations: button morph (record -> stop), gentle transitions, no jank. Animations respect the system "reduce animations" setting.
- Haptic feedback on start and stop.
- Edge-to-edge layout, correct handling of notches, foldables, tablets and landscape.
- Large touch targets, readable text, TalkBack labels on every control.
- Languages: English first. Put all text in string resources so translating (e.g. Hindi) is easy.
- First-run walkthrough of 3 short screens: what it does, what permissions it needs and why, a privacy promise (offline).

## 5. Library (recordings manager)

| Feature | Tier |
|---------|------|
| Grid/list with thumbnails, duration, size, date | MVP |
| Play in the built-in player (speed, seek, fullscreen) | MVP |
| Rename, delete (with confirm), multi-select | MVP |
| Share through the system share sheet (MediaStore URI, explicit tap) | MVP |
| Lossless trim using `MediaExtractor` + `MediaMuxer` (no libraries) | V1.1 |
| Merge clips, extract audio, mute audio | V2 |
| Compress / reduce size | V2 |
| Optional lock of the library screen (`FLAG_SECURE`, blank in recents) | V1.1 |

## 6. Storage

- Default save location through MediaStore (`Movies/ScreenRec`), no storage permission.
- Optional: choose another folder through the system folder picker (Storage Access Framework), again no broad storage permission.
- Free-space check before and during recording. Clear message, never a silent failure.
- Estimated size and remaining recording time shown before you start.
- Cleanup of unfinished/orphan files at next launch.

## 7. Performance and smoothness targets

- Use the hardware encoder. Do all heavy work off the main thread.
- Cold start under 1 second on a mid-range phone. Main screen 60 fps.
- Recording overhead low enough that a game stays playable; offer a "Light mode" preset (720p, 30 fps, lower bitrate) for weak phones.
- Detect device capability at runtime (`MediaCodecList`, `CamcorderProfile`) and pick safe defaults automatically.
- Watch thermal state on Android 10+ (`PowerManager.addThermalStatusListener`) and warn or lower quality before the phone overheats.
- Keep the file valid if the process is killed: finalise cleanly, recover or delete partials.
- No memory leaks: release recorder, display and projection in `finally`.
- Small APK (target under 3 MB), no third-party libraries, R8 shrinking on.
- Never record more than the user asked: no background recording, no auto-start.

## 8. Android version compatibility

| Android | API | Notes |
|---------|-----|-------|
| 5.0 - 6.0 | 21-23 | Basic recording works. No pause, no Quick Tile, no internal audio. Use app-specific storage. Simplest UI path |
| 7.0 - 9 | 24-28 | Adds pause/resume, Quick Settings tile, notification channels (8+) |
| 10 | 29 | Foreground service required for projection. Scoped storage. Internal audio available |
| 11 - 12 | 30-32 | Dynamic colour (12). Tighter background rules and overlay handling |
| 13 | 33 | Notification permission is a runtime prompt. Per-app language |
| 14 - 15 | 34-35 | Foreground service types and `FOREGROUND_SERVICE_MEDIA_PROJECTION` required. Single-app capture and token rules. Test carefully |

Decision to confirm with the owner:

- **Secure default: `minSdk 29`** (Android 10+). Simplest and safest, covers roughly 90%+ of active phones.
- **Wider option: `minSdk 21`**. The user wants old phones too, so this needs extra code paths: legacy storage, no foreground-service type, feature gating. Each gated feature must degrade quietly instead of crashing.

Use feature checks like `Build.VERSION.SDK_INT >= ...` in one small compatibility class so the rest of the code stays clean.

## 9. Settings screen

Video (resolution, fps, bitrate, codec) | Audio (source, volume) | Controls (bubble, shake, tile, countdown) |
Storage (location, naming pattern, auto-cleanup) | Appearance (theme, dynamic colour, language) |
Safety (library lock, protected-content notice) | About (version, signing fingerprint, SHA-256, privacy statement, open-source notice).

## 10. OEM and reliability notes

- Some brands (Xiaomi, Oppo, Vivo, Realme, Samsung, Huawei) kill background services aggressively. Add a gentle in-app help page with steps for battery optimisation settings. Do not ask for exact-alarm or all-files permissions.
- Handle "another app is using the screen capture" and "no encoder available" with plain-language errors.
- Handle interruptions: incoming call, screen lock, rotation, low battery, storage full, user revoking projection.

## 11. Things we deliberately will NOT add

Hidden mode, boot auto-start, remote control, cloud upload or account sign-in, ads or analytics, call recording,
bypassing protected (`FLAG_SECURE`) content, accessibility-service tricks. These protect users and keep the app trustworthy.

## 12. Release plan

- **MVP**: start/stop/pause, resolution/fps, mic, notification + Quick Tile, library with play/share/delete, Material 3 UI, secure storage.
- **V1.1**: floating bubble, internal audio, shake to stop, trim, HEVC, screenshot, auto-stop, library lock, shortcuts.
- **V2**: merge, compress, GIF, widget, audio mix, more languages.

## 13. Quality bar before each release

- Tested on at least: one Android 5-7 device, one Android 10-11, one Android 13, one Android 14-15, a low-RAM phone, a tablet or foldable.
- All items in the security test matrix pass.
- 30-minute recording test with no crash, no overheating warning at default settings, valid playable file.
- Accessibility check: TalkBack, large font, dark mode.
- APK signed, hash and certificate fingerprint published.

## 14. Instructions for the AI building it

1. Build in the order MVP -> V1.1 -> V2; ship each tier working before starting the next.
2. Keep one `Compat` class for all version checks, and one `RecorderService` state machine.
3. Follow the permission whitelist and code patterns in `SECURITY_BUILD_RULES_FOR_AI.md`.
4. Mark anything not compiled or tested as **untested**. Never claim it is "fully secure".
