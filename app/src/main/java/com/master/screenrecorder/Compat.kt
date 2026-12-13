package com.master.screenrecorder

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Point
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.security.MessageDigest

/**
 * The one place for Android version checks. Every API newer than minSdk 21 is called from
 * here behind a direct `Build.VERSION.SDK_INT` check, so the rest of the code stays clean and
 * a gated feature degrades quietly instead of crashing on an old phone.
 */
object Compat {

    private val sdk: Int get() = Build.VERSION.SDK_INT

    // ---- Feature gates -------------------------------------------------------------------

    /** MediaRecorder.pause()/resume(): Android 7.0+. */
    fun canPause(): Boolean = Build.VERSION.SDK_INT >= 24

    /** AudioPlaybackCapture (internal audio): Android 10+. */
    fun canInternalAudio(): Boolean = Build.VERSION.SDK_INT >= 29

    /** Material You system palette: Android 12+. */
    fun canDynamicColor(): Boolean = Build.VERSION.SDK_INT >= 31

    /** Scoped storage through MediaStore with IS_PENDING: Android 10+. Older phones use app-private storage. */
    fun usesMediaStore(): Boolean = Build.VERSION.SDK_INT >= 29

    /** MediaRecorder.VideoEncoder.HEVC: Android 7.0+. */
    fun canHevc(): Boolean = Build.VERSION.SDK_INT >= 24

    /** POST_NOTIFICATIONS runtime permission: Android 13+. */
    fun needsNotificationPermission(): Boolean = Build.VERSION.SDK_INT >= 33

    /** PowerManager thermal status: Android 10+. */
    fun hasThermalApi(): Boolean = Build.VERSION.SDK_INT >= 29

    /** MediaPlayer playback speed: Android 6.0+. */
    fun canChangeSpeed(): Boolean = Build.VERSION.SDK_INT >= 23

    /** Runtime permissions exist: Android 6.0+. */
    fun hasRuntimePermissions(): Boolean = Build.VERSION.SDK_INT >= 23

    /** MediaStore.QUERY_ARG_MATCH_PENDING (Android 11+); Android 10 uses setIncludePending(). */
    fun hasQueryMatchPending(): Boolean = Build.VERSION.SDK_INT >= 30

    /** Android 14+ partial / single-app screen capture. */
    fun hasSingleAppCapture(): Boolean = Build.VERSION.SDK_INT >= 34

    // ---- Permissions ---------------------------------------------------------------------

    fun hasPermission(ctx: Context, permission: String): Boolean =
        if (Build.VERSION.SDK_INT >= 23) {
            ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        } else {
            true // install-time grant on Android 5.x
        }

    fun hasMicPermission(ctx: Context): Boolean = hasPermission(ctx, Manifest.permission.RECORD_AUDIO)

    fun hasNotificationPermission(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun requestPermissions(activity: Activity, permissions: Array<String>, requestCode: Int) {
        if (Build.VERSION.SDK_INT >= 23) activity.requestPermissions(permissions, requestCode)
    }

    fun notificationPermissionName(): String? =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null

    fun canDrawOverlays(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 23) Settings.canDrawOverlays(ctx) else true

    /** Explicit intent to the system overlay-permission screen for our own package only. */
    fun overlaySettingsIntent(ctx: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 23) {
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName))
        } else {
            null
        }

    /** A window context for overlay windows (Android 12+), so a Service may add a window correctly. */
    fun overlayContext(ctx: Context): Context {
        if (Build.VERSION.SDK_INT < 31) return ctx
        val dm = ctx.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return ctx
        val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return ctx
        return try {
            ctx.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } catch (e: RuntimeException) {
            ctx
        }
    }

    @Suppress("DEPRECATION")
    fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    // ---- PendingIntent / notifications ---------------------------------------------------

    /** FLAG_IMMUTABLE on every PendingIntent (Android 6.0+; older versions have no such flag). */
    fun immutableFlags(): Int =
        if (Build.VERSION.SDK_INT >= 23) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    const val CHANNEL_RECORDING = "recording"
    const val CHANNEL_RESULTS = "results"

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val rec = NotificationChannel(
            CHANNEL_RECORDING,
            ctx.getString(R.string.channel_recording),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = ctx.getString(R.string.channel_recording_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val res = NotificationChannel(
            CHANNEL_RESULTS,
            ctx.getString(R.string.channel_results),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = ctx.getString(R.string.channel_results_desc)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        nm.createNotificationChannels(listOf(rec, res))
    }

    @Suppress("DEPRECATION")
    fun notificationBuilder(ctx: Context, channel: String): Notification.Builder {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel) else Notification.Builder(ctx)
        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(if (channel == CHANNEL_RECORDING) Notification.PRIORITY_DEFAULT else Notification.PRIORITY_LOW)
            b.setSound(null)
        }
        if (Build.VERSION.SDK_INT >= 31 && channel == CHANNEL_RECORDING) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b
    }

    @Suppress("DEPRECATION")
    fun notificationAction(ctx: Context, icon: Int, title: CharSequence, pi: PendingIntent): Notification.Action =
        if (Build.VERSION.SDK_INT >= 23) {
            Notification.Action.Builder(Icon.createWithResource(ctx, icon), title, pi).build()
        } else {
            Notification.Action.Builder(icon, title, pi).build()
        }

    /**
     * startForeground with the right service type. Must be called after the user granted the
     * screen-capture consent and before MediaProjectionManager.getMediaProjection().
     */
    fun startForeground(service: Service, id: Int, notification: Notification, withMic: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (withMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            service.startForeground(id, notification, type)
        } else if (Build.VERSION.SDK_INT >= 29) {
            // Android 10 has no microphone service type; mediaProjection is the required one.
            service.startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            service.startForeground(id, notification)
        }
    }

    @Suppress("DEPRECATION")
    fun stopForeground(service: Service) {
        if (Build.VERSION.SDK_INT >= 24) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            service.stopForeground(true)
        }
    }

    /**
     * Dynamic receiver for protected system broadcasts (screen off, battery). On Android 13+ it
     * is registered as not exported. On older versions only the system can send these actions.
     */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun registerSystemReceiver(ctx: Context, receiver: BroadcastReceiver, filter: IntentFilter): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, filter)
        }

    // ---- Intents -------------------------------------------------------------------------

    /** Type-safe read of an Intent extra (never an arbitrary Parcelable class). */
    @Suppress("DEPRECATION")
    fun intentExtra(intent: Intent, key: String): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(key, Intent::class.java)
        } else {
            intent.getParcelableExtra(key) as? Intent
        }

    // ---- Media ---------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    fun newMediaRecorder(ctx: Context): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()

    fun pauseRecorder(recorder: MediaRecorder): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        recorder.pause()
        return true
    }

    fun resumeRecorder(recorder: MediaRecorder): Boolean {
        if (Build.VERSION.SDK_INT < 24) return false
        recorder.resume()
        return true
    }

    /** MediaRecorder encoder constant for HEVC, or H.264 when HEVC is not available. */
    fun recorderVideoEncoder(hevc: Boolean): Int =
        if (hevc && Build.VERSION.SDK_INT >= 24) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264

    fun isHardwareCodec(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 29) return info.isHardwareAccelerated && !info.isAlias
        val n = info.name.lowercase()
        return !(n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains("sw") || n.startsWith("omx.ffmpeg."))
    }

    /** MediaMuxer(FileDescriptor, int): Android 8.0+. Older versions need a file path. */
    fun canMuxToFd(): Boolean = Build.VERSION.SDK_INT >= 26

    fun newMuxer(fd: java.io.FileDescriptor): android.media.MediaMuxer {
        if (Build.VERSION.SDK_INT < 26) throw java.io.IOException("MediaMuxer(fd) needs Android 8.0")
        return android.media.MediaMuxer(fd, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    fun setPlaybackSpeed(mp: MediaPlayer, speed: Float): Boolean {
        if (Build.VERSION.SDK_INT < 23) return false
        return try {
            mp.playbackParams = mp.playbackParams.setSpeed(speed)
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    // ---- Thermal -------------------------------------------------------------------------

    fun thermalStatus(ctx: Context): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return 0
        return pm.currentThermalStatus
    }

    /** Returns a token for [removeThermalListener], or null when unsupported. */
    fun addThermalListener(ctx: Context, onChange: (Int) -> Unit): Any? {
        if (Build.VERSION.SDK_INT < 29) return null
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return null
        val l = PowerManager.OnThermalStatusChangedListener { onChange(it) }
        pm.addThermalStatusListener(ctx.mainExecutor, l)
        return l
    }

    fun removeThermalListener(ctx: Context, token: Any?) {
        if (Build.VERSION.SDK_INT < 29 || token == null) return
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return
        (token as? PowerManager.OnThermalStatusChangedListener)?.let { pm.removeThermalStatusListener(it) }
    }

    /** PowerManager.THERMAL_STATUS_SEVERE is 3 and THERMAL_STATUS_CRITICAL is 4 (Android 10+). */
    const val THERMAL_MODERATE = 2
    const val THERMAL_SEVERE = 3
    const val THERMAL_CRITICAL = 4

    // ---- Battery -------------------------------------------------------------------------

    /** True when the battery is at or below [percent] and not charging. Uses the sticky broadcast. */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun isBatteryLow(ctx: Context, percent: Int): Boolean {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val i: Intent = try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(null, filter)
            }
        } catch (e: RuntimeException) {
            null
        } ?: return false
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
        if (level < 0 || scale <= 0 || plugged != 0) return false
        return level * 100 / scale <= percent
    }

    // ---- Calls (no READ_PHONE_STATE: AudioManager mode needs no permission) --------------

    fun isInCall(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val mode = am.mode
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    // ---- Display -------------------------------------------------------------------------

    /** Real size of the default display in pixels, in its current orientation. */
    @Suppress("DEPRECATION")
    fun displaySize(ctx: Context): Point {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val wm = ctx.getSystemService(WindowManager::class.java)
                val b = wm.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) return Point(b.width(), b.height())
            } catch (e: RuntimeException) {
                // non-visual context on some builds: fall back to the display itself
            }
        }
        val p = Point()
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
        dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.getRealSize(p)
        if (p.x <= 0 || p.y <= 0) {
            val m = ctx.resources.displayMetrics
            p.set(m.widthPixels, m.heightPixels)
        }
        return p
    }

    @Suppress("DEPRECATION")
    fun color(ctx: Context, res: Int): Int =
        if (Build.VERSION.SDK_INT >= 23) ctx.getColor(res) else ctx.resources.getColor(res)

    fun densityDpi(ctx: Context): Int {
        val dpi = ctx.resources.displayMetrics.densityDpi
        return if (dpi > 0) dpi else DisplayMetrics.DENSITY_DEFAULT
    }

    /** False when the user turned animations off (developer options or "Remove animations"). */
    fun animationsEnabled(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 26) return android.animation.ValueAnimator.areAnimatorsEnabled()
        val scale = try {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (e: RuntimeException) {
            1f
        }
        return scale > 0f
    }

    fun hapticConfirm(view: View) {
        val c = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
        view.performHapticFeedback(c)
    }

    fun hapticReject(view: View) {
        val c = if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.VIRTUAL_KEY
        view.performHapticFeedback(c)
    }

    /** IME_FLAG_NO_PERSONALIZED_LEARNING exists from Android 8.0. */
    fun noPersonalizedLearningImeFlag(): Int =
        if (Build.VERSION.SDK_INT >= 26) {
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
                android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        } else {
            android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }

    // ---- Window / edge-to-edge -----------------------------------------------------------

    @Suppress("DEPRECATION")
    fun edgeToEdge(window: Window, lightBars: Boolean) {
        // Create the decor view first: on Android 11, Window.getInsetsController() throws an
        // NPE inside PhoneWindow when it is called before the decor view exists.
        window.decorView
        window.statusBarColor = 0x00000000
        window.navigationBarColor = if (Build.VERSION.SDK_INT >= 27) 0x00000000 else 0x66000000
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (lightBars) mask else 0, mask)
        } else {
            var flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            if (lightBars && Build.VERSION.SDK_INT >= 23) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (lightBars && Build.VERSION.SDK_INT >= 27) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = flags
        }
    }

    /** Pads [view] by the system bar and cutout insets. Extra padding from XML is kept. */
    @Suppress("DEPRECATION")
    fun applySystemBarPadding(view: View, top: Boolean = true, bottom: Boolean = true) {
        val l = view.paddingLeft
        val t = view.paddingTop
        val r = view.paddingRight
        val b = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(l + i.left, t + if (top) i.top else 0, r + i.right, b + if (bottom) i.bottom else 0)
            } else {
                v.setPadding(
                    l + insets.systemWindowInsetLeft,
                    t + if (top) insets.systemWindowInsetTop else 0,
                    r + insets.systemWindowInsetRight,
                    b + if (bottom) insets.systemWindowInsetBottom else 0
                )
            }
            insets
        }
        view.requestApplyInsets()
    }

    @Suppress("DEPRECATION")
    fun setImmersive(window: Window, immersive: Boolean) {
        window.decorView // see edgeToEdge(): decor must exist before getInsetsController()
        if (Build.VERSION.SDK_INT >= 30) {
            val c = window.insetsController ?: return
            if (immersive) {
                c.hide(WindowInsets.Type.systemBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                c.show(WindowInsets.Type.systemBars())
            }
        } else {
            val base = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            window.decorView.systemUiVisibility = if (immersive) {
                base or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                base
            }
        }
    }

    /** FLAG_SECURE blanks the window in screenshots, screen recordings and (on 33+) the recents preview. */
    fun setSecure(activity: Activity, secure: Boolean) {
        if (secure) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!secure)
    }

    /** Predictive-back aware back handling. Returns a token for [unregisterBack]. */
    fun registerBack(activity: Activity, onBack: () -> Unit): Any? {
        if (Build.VERSION.SDK_INT < 33) return null
        val cb = OnBackInvokedCallback { onBack() }
        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        return cb
    }

    fun unregisterBack(activity: Activity, token: Any?) {
        if (Build.VERSION.SDK_INT < 33 || token == null) return
        (token as? OnBackInvokedCallback)?.let { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
    }

    // ---- Storage / identity --------------------------------------------------------------

    /** Free bytes on the volume that holds [dir]. */
    fun freeBytes(dir: File?): Long = try {
        if (dir == null) 0L else StatFs(dir.path).availableBytes
    } catch (e: IllegalArgumentException) {
        0L
    }

    /** SHA-256 of our signing certificate, shown in About so users can compare with the published value. */
    @Suppress("DEPRECATION")
    @SuppressLint("PackageManagerGetSignatures") // display only, never used for a trust decision
    fun signingCertSha256(ctx: Context): String? = try {
        val pm = ctx.packageManager
        val bytes: ByteArray? = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
            info.signatures?.firstOrNull()?.toByteArray()
        }
        bytes?.let { hex(MessageDigest.getInstance("SHA-256").digest(it)) }
    } catch (e: Exception) {
        null
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
}
