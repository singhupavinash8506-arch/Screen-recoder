package com.master.screenrecorder.recorder

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.recorder.RecorderState.Phase
import com.master.screenrecorder.recorder.RecorderState.Snapshot
import com.master.screenrecorder.settings.AppSettings
import com.master.screenrecorder.storage.Storage
import com.master.screenrecorder.ui.LibraryActivity
import com.master.screenrecorder.ui.MainActivity
import com.master.screenrecorder.ui.ScreenshotActivity
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The only recorder. Not exported, no intent filters: only this app can reach it.
 *
 * State machine (RecorderState): IDLE -> STARTING -> RECORDING -> STOPPING -> IDLE.
 * Illegal transitions are ignored. All recording work runs on one worker thread, so commands
 * from the UI, the notification, the bubble and system callbacks are serialised.
 *
 * Consent: ACTION_START carries the MediaProjection result for exactly one hand-off. The result
 * Intent is read into a local, used once for getMediaProjection() and dropped. It is never
 * stored in a field, preference, file or saved state. Every recording needs a fresh consent.
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_START = "com.master.screenrecorder.action.START"
        const val ACTION_STOP = "com.master.screenrecorder.action.STOP"
        const val ACTION_PAUSE = "com.master.screenrecorder.action.PAUSE"
        const val ACTION_RESUME = "com.master.screenrecorder.action.RESUME"
        const val ACTION_SCREENSHOT = "com.master.screenrecorder.action.SCREENSHOT"
        private const val ACTION_REPOST = "com.master.screenrecorder.action.REPOST"

        private const val EXTRA_RESULT_CODE = "com.master.screenrecorder.extra.RESULT_CODE"
        private const val EXTRA_RESULT_DATA = "com.master.screenrecorder.extra.RESULT_DATA"

        private val ACTIONS = setOf(ACTION_START, ACTION_STOP, ACTION_PAUSE, ACTION_RESUME, ACTION_SCREENSHOT, ACTION_REPOST)
        private val START_EXTRAS = setOf(EXTRA_RESULT_CODE, EXTRA_RESULT_DATA)

        private const val NOTIF_ID = 1001
        private const val RESULT_NOTIF_ID = 1002
        private const val START_GRACE_MS = 450L
        private const val SCREENSHOT_DELAY_MS = 700L

        /** Explicit hand-off intent. Built by MainActivity right after the system consent. */
        fun startIntent(ctx: Context, resultCode: Int, data: Intent): Intent =
            Intent(ctx, RecorderService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)

        /** Control command from our own UI. Ignored when nothing is recording. */
        fun send(ctx: Context, action: String) {
            if (action == ACTION_START || action !in ACTIONS) return
            if (!RecorderState.current.active) return
            ctx.startService(Intent(ctx, RecorderService::class.java).setAction(action))
        }
    }

    private lateinit var worker: HandlerThread
    private lateinit var wh: Handler
    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: AppSettings

    // Worker-thread state
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var engine: Engine? = null
    private var target: Storage.OutputTarget? = null
    private var cfg: RecordingConfig? = null
    private var shake: ShakeDetector? = null
    private var thermalToken: Any? = null
    private var receiverRegistered = false
    private var lastSpaceCheck = 0L
    private var lastBatteryCheck = 0L
    private var thermalWarned = false
    private var contentHidden = false
    private var capturing = false

    // Main-thread state
    private var bubble: Bubble? = null

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        Compat.createChannels(this)
        worker = HandlerThread("msr-recorder").apply { start() }
        wh = Handler(worker.looper)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || !isValid(intent)) {
            stopIfIdle()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> wh.post { requestStop(R.string.note_stopped_user) }
            ACTION_PAUSE -> wh.post { pause(R.string.note_paused_user) }
            ACTION_RESUME -> wh.post { resume() }
            ACTION_SCREENSHOT -> wh.postDelayed({ takeScreenshot() }, SCREENSHOT_DELAY_MS)
            ACTION_REPOST -> wh.post { if (RecorderState.current.active) updateNotification() }
        }
        // Never restarted by the system with a null intent: no silent restarts.
        return START_NOT_STICKY
    }

    /** Explicit component, allow-listed action, no data/categories, only the expected extras. */
    private fun isValid(intent: Intent): Boolean {
        val action = intent.action ?: return false
        if (action !in ACTIONS) return false
        val c = intent.component ?: return false
        if (c.packageName != packageName || c.className != RecorderService::class.java.name) return false
        if (intent.data != null || !intent.categories.isNullOrEmpty()) return false
        val keys: Set<String> = try {
            intent.extras?.keySet() ?: emptySet()
        } catch (e: RuntimeException) {
            return false // malformed parcel
        }
        val allowed = if (action == ACTION_START) START_EXTRAS else emptySet()
        return allowed.containsAll(keys)
    }

    private fun stopIfIdle() {
        if (!RecorderState.current.active) stopSelf()
    }

    // ---- Start ---------------------------------------------------------------------------------

    /** Main thread. */
    private fun handleStart(intent: Intent) {
        if (RecorderState.current.active) return // one recording at a time; this consent is dropped unused
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        var data: Intent? = Compat.intentExtra(intent, EXTRA_RESULT_DATA)
        if (code != Activity.RESULT_OK || data == null) {
            stopSelf()
            return
        }
        val audio = settings.audio
        val withAudio = audio != AppSettings.AUDIO_NONE && Compat.hasMicPermission(this) &&
            (audio != AppSettings.AUDIO_INTERNAL || Compat.canInternalAudio())
        RecorderState.set(Snapshot(phase = Phase.STARTING, withAudio = withAudio, eventId = RecorderState.current.eventId))

        // Foreground first (Android 10+ requires it, Android 14+ checks the type), then the projection.
        try {
            Compat.startForeground(this, NOTIF_ID, buildNotification(), withAudio)
        } catch (e: RuntimeException) {
            data = null
            fail(R.string.err_foreground)
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p: MediaProjection? = try {
            mpm.getMediaProjection(code, data)
        } catch (e: RuntimeException) {
            null
        }
        data = null // the one-time hand-off is over
        if (p == null) {
            fail(R.string.err_projection)
            return
        }
        // Callback before any VirtualDisplay (required on Android 14+).
        p.registerCallback(projectionCallback, wh)
        wh.post {
            projection = p
            prepare()
        }
    }

    /** Worker. Checks, config, output file, encoder; then waits for the countdown. */
    private fun prepare() {
        if (RecorderState.current.phase != Phase.STARTING) return
        val p = projection ?: return fail(R.string.err_projection)
        try {
            if (Storage.freeBytes(this) < Storage.MIN_FREE_TO_START) return fail(R.string.err_storage_low)
            if (settings.lowBatteryStop && Compat.isBatteryLow(this, AppSettings.LOW_BATTERY_PERCENT)) {
                return fail(R.string.err_battery_low)
            }
            val caps = Capabilities.get(this)
            val c = RecordingConfig.resolve(this, settings, caps) ?: return fail(R.string.err_no_encoder)
            if (c.withAudio && Compat.isInCall(this)) return fail(R.string.err_in_call)
            cfg = c
            val t = Storage.createVideo(this, Storage.newVideoName())
            target = t
            val e: Engine = if (c.audio == AppSettings.AUDIO_INTERNAL && Compat.canInternalAudio()) {
                CodecEngine(c, p, t.fd()) { wh.post { requestStop(R.string.err_recorder) } }
            } else {
                MediaRecorderEngine(
                    this, c, t.fd(),
                    onError = { wh.post { requestStop(R.string.err_recorder) } },
                    onLimitReached = { wh.post { requestStop(R.string.note_stopped_storage) } }
                )
            }
            engine = e
            if (e.fellBackToH264) RecorderState.event(R.string.note_hevc_fallback)
            val delay = c.countdownSec * 1000L + START_GRACE_MS
            RecorderState.update { it.copy(countdownEnd = SystemClock.elapsedRealtime() + delay, withAudio = c.withAudio) }
            updateNotification()
            wh.postDelayed(startRunnable, delay)
        } catch (e: IOException) {
            fail(R.string.err_start)
        } catch (e: RuntimeException) {
            fail(R.string.err_start)
        }
    }

    private val startRunnable = Runnable {
        if (RecorderState.current.phase != Phase.STARTING) return@Runnable
        val p = projection
        val e = engine
        val c = cfg
        if (p == null || e == null || c == null) {
            fail(R.string.err_start)
            return@Runnable
        }
        try {
            display = p.createVirtualDisplay(
                "MasterScreenRecorder", c.width, c.height, c.dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, e.inputSurface, null, wh
            )
            e.start()
        } catch (ex: RuntimeException) {
            fail(R.string.err_start)
            return@Runnable
        }
        val now = SystemClock.elapsedRealtime()
        RecorderState.update {
            it.copy(phase = Phase.RECORDING, paused = false, accumulatedMs = 0L, segmentStart = now, countdownEnd = 0L, noteRes = 0)
        }
        startMonitors()
        updateNotification()
        wh.postDelayed(tick, 1_000L)
    }

    // ---- Monitors (storage, battery, calls, screen lock, thermal, shake, bubble) ---------------

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                wh.post { if (settings.pauseOnLock) pause(R.string.note_paused_lock) }
            }
        }
    }

    private fun startMonitors() {
        try {
            Compat.registerSystemReceiver(this, screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
            receiverRegistered = true
        } catch (e: RuntimeException) {
            receiverRegistered = false
        }
        thermalWarned = false
        thermalToken = Compat.addThermalListener(this) { status -> wh.post { onThermal(status) } }
        if (settings.shakeToStop) {
            shake = ShakeDetector(this, settings.shakeSensitivity, wh) { wh.post { requestStop(R.string.note_stopped_shake) } }
                .also { if (!it.start()) shake = null }
        }
        if (settings.bubble && Compat.canDrawOverlays(this)) {
            val hide = settings.bubbleHidden
            main.post {
                if (!RecorderState.current.active) return@post
                val b = Bubble(this, hide, bubbleCallbacks)
                bubble = if (b.show()) b else null
            }
        }
    }

    private fun stopMonitors() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (e: IllegalArgumentException) {
                // not registered
            }
            receiverRegistered = false
        }
        Compat.removeThermalListener(this, thermalToken)
        thermalToken = null
        shake?.stop()
        shake = null
        main.post {
            bubble?.remove()
            bubble = null
        }
    }

    private val bubbleCallbacks = object : Bubble.Callbacks {
        override fun onTogglePause() {
            wh.post { if (RecorderState.current.paused) resume() else pause(R.string.note_paused_user) }
        }

        override fun onStop() {
            wh.post { requestStop(R.string.note_stopped_user) }
        }

        override fun onScreenshot() {
            wh.postDelayed({ takeScreenshot() }, 150L)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = RecorderState.current
            if (s.phase != Phase.RECORDING) return
            val now = SystemClock.elapsedRealtime()
            val c = cfg
            if (c != null && c.autoStopMs > 0 && s.elapsedMs(now) >= c.autoStopMs) {
                requestStop(R.string.note_stopped_timer)
                return
            }
            if (now - lastSpaceCheck >= 5_000L) {
                lastSpaceCheck = now
                if (Storage.freeBytes(this@RecorderService) < Storage.MIN_FREE_DURING) {
                    requestStop(R.string.note_stopped_storage)
                    return
                }
            }
            if (now - lastBatteryCheck >= 30_000L) {
                lastBatteryCheck = now
                if (settings.lowBatteryStop && Compat.isBatteryLow(this@RecorderService, AppSettings.LOW_BATTERY_PERCENT)) {
                    requestStop(R.string.note_stopped_battery)
                    return
                }
            }
            // Never record a phone call: pause audio recordings while a call is active
            // (stop on Android 5-6 where pause does not exist).
            if (c != null && c.withAudio && !s.paused && Compat.isInCall(this@RecorderService)) {
                if (!pause(R.string.note_paused_call)) {
                    requestStop(R.string.note_stopped_call)
                    return
                }
            }
            wh.postDelayed(this, 1_000L)
        }
    }

    private fun onThermal(status: Int) {
        if (RecorderState.current.phase != Phase.RECORDING) return
        if (status >= Compat.THERMAL_CRITICAL) {
            requestStop(R.string.note_stopped_thermal)
        } else if (status >= Compat.THERMAL_SEVERE && !thermalWarned) {
            thermalWarned = true
            RecorderState.update { it.copy(noteRes = R.string.note_thermal) }
            RecorderState.event(R.string.note_thermal)
            updateNotification()
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        // User tapped the system "stop sharing" chip, the screen locked on Android 15+,
        // or another app took over screen capture.
        override fun onStop() {
            when (RecorderState.current.phase) {
                Phase.RECORDING -> requestStop(R.string.note_stopped_system)
                Phase.STARTING -> fail(R.string.note_stopped_system)
                else -> Unit
            }
        }

        // Android 14+: single-app capture. The VirtualDisplay keeps its size; the system scales
        // the captured app into it, so a resize never breaks the file.
        override fun onCapturedContentResize(width: Int, height: Int) = Unit

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (contentHidden == !isVisible) return
            contentHidden = !isVisible
            if (RecorderState.current.phase == Phase.RECORDING) {
                RecorderState.update { it.copy(noteRes = if (isVisible) 0 else R.string.note_content_hidden) }
                updateNotification()
            }
        }
    }

    // ---- Pause / resume ------------------------------------------------------------------------

    /** Worker. @return false when pausing is not possible. */
    private fun pause(noteRes: Int): Boolean {
        val s = RecorderState.current
        if (s.phase != Phase.RECORDING) return false
        if (s.paused) return true
        val e = engine ?: return false
        if (!e.pause()) return false
        val now = SystemClock.elapsedRealtime()
        RecorderState.update { it.copy(paused = true, accumulatedMs = it.elapsedMs(now), segmentStart = 0L, noteRes = noteRes) }
        main.post { bubble?.setPaused(true) }
        updateNotification()
        return true
    }

    private fun resume() {
        val s = RecorderState.current
        if (s.phase != Phase.RECORDING || !s.paused) return
        if (cfg?.withAudio == true && Compat.isInCall(this)) {
            RecorderState.event(R.string.err_resume_call)
            return
        }
        val e = engine ?: return
        if (!e.resume()) return
        RecorderState.update { it.copy(paused = false, segmentStart = SystemClock.elapsedRealtime(), noteRes = 0) }
        main.post { bubble?.setPaused(false) }
        updateNotification()
    }

    // ---- Stop ----------------------------------------------------------------------------------

    /** Worker. */
    private fun requestStop(reasonRes: Int) {
        when (RecorderState.current.phase) {
            Phase.STARTING -> fail(R.string.note_cancelled)
            Phase.RECORDING -> {
                RecorderState.update { it.copy(phase = Phase.STOPPING, accumulatedMs = it.elapsedMs(), segmentStart = 0L) }
                updateNotification()
                finishRecording(reasonRes)
            }
            else -> Unit // IDLE or already STOPPING: ignore
        }
    }

    private fun finishRecording(reasonRes: Int) {
        wh.removeCallbacks(tick)
        stopMonitors()
        var ok = false
        try {
            ok = engine?.stop() ?: false
        } finally {
            releaseAll()
        }
        val t = target
        target = null
        val saved = if (ok && t != null) t.commit() else {
            t?.discard()
            false
        }
        endSession(if (saved) R.string.result_saved else R.string.result_not_saved, reasonRes, saved)
    }

    /** Worker (posts itself there). Ends a session that never produced a file. */
    private fun fail(res: Int) {
        if (Looper.myLooper() != worker.looper) {
            wh.post { fail(res) }
            return
        }
        if (!RecorderState.current.active) return
        wh.removeCallbacks(startRunnable)
        wh.removeCallbacks(tick)
        stopMonitors()
        releaseAll()
        target?.discard()
        target = null
        endSession(res, 0, false)
    }

    /** Order from the rules file: recorder released, display released, projection stopped. */
    private fun releaseAll() {
        try {
            engine?.release()
        } catch (e: RuntimeException) {
            // ignore
        }
        engine = null
        try {
            display?.release()
        } catch (e: RuntimeException) {
            // ignore
        }
        display = null
        projection?.let { p ->
            try {
                p.unregisterCallback(projectionCallback)
            } catch (e: RuntimeException) {
                // ignore
            }
            try {
                p.stop()
            } catch (e: RuntimeException) {
                // ignore
            }
        }
        projection = null
        target?.closeFd()
        cfg = null
        capturing = false
        contentHidden = false
    }

    private fun endSession(resultRes: Int, reasonRes: Int, saved: Boolean) {
        val prev = RecorderState.current
        RecorderState.set(Snapshot(phase = Phase.IDLE, noteRes = reasonRes, eventId = prev.eventId + 1, eventRes = resultRes))
        postResult(resultRes, reasonRes, saved)
        // On the main thread, which also runs onStartCommand: if a new START already arrived,
        // the new session keeps the service and its notification.
        main.post {
            if (!RecorderState.current.active) {
                Compat.stopForeground(this)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        // Normally IDLE here. If we are destroyed mid-recording, finish the file first.
        if (RecorderState.current.active && worker.isAlive) {
            val latch = CountDownLatch(1)
            wh.post {
                try {
                    if (RecorderState.current.phase == Phase.RECORDING) requestStop(R.string.note_stopped_system)
                    else fail(R.string.note_stopped_system)
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(4, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        bubble?.remove()
        bubble = null
        worker.quitSafely()
        super.onDestroy()
    }

    // ---- Screenshot ----------------------------------------------------------------------------

    /** Worker. Briefly points the VirtualDisplay at an ImageReader (the video freezes ~0.1 s). */
    private fun takeScreenshot() {
        if (RecorderState.current.phase != Phase.RECORDING || capturing) return
        val vd = display ?: return
        val e = engine ?: return
        val c = cfg ?: return
        capturing = true
        main.post { bubble?.setHiddenForCapture(true) }
        wh.postDelayed({ grabFrame(vd, e, c) }, 120L)
    }

    private fun grabFrame(vd: VirtualDisplay, e: Engine, c: RecordingConfig) {
        if (display !== vd || engine !== e) {
            capturing = false
            main.post { bubble?.setHiddenForCapture(false) }
            return
        }
        val reader = try {
            ImageReader.newInstance(c.width, c.height, PixelFormat.RGBA_8888, 2)
        } catch (ex: RuntimeException) {
            capturing = false
            main.post { bubble?.setHiddenForCapture(false) }
            RecorderState.event(R.string.err_screenshot)
            return
        }
        var done = false
        fun restore() {
            if (done) return
            done = true
            try {
                if (display === vd) vd.surface = e.inputSurface
            } catch (ex: RuntimeException) {
                // display already released
            }
            reader.setOnImageAvailableListener(null, null)
            try {
                reader.close()
            } catch (ex: RuntimeException) {
                // ignore
            }
            capturing = false
            main.post { bubble?.setHiddenForCapture(false) }
        }
        reader.setOnImageAvailableListener({ r ->
            if (done) return@setOnImageAvailableListener
            val img = try {
                r.acquireLatestImage()
            } catch (ex: RuntimeException) {
                null
            } ?: return@setOnImageAvailableListener
            val bmp = try {
                toBitmap(img, c.width, c.height)
            } catch (ex: RuntimeException) {
                null
            } finally {
                img.close()
            }
            restore()
            if (bmp == null) RecorderState.event(R.string.err_screenshot) else saveScreenshot(bmp)
        }, wh)
        try {
            vd.surface = reader.surface
        } catch (ex: RuntimeException) {
            restore()
            RecorderState.event(R.string.err_screenshot)
            return
        }
        wh.postDelayed({
            if (!done) {
                restore()
                RecorderState.event(R.string.err_screenshot)
            }
        }, 1_500L)
    }

    private fun toBitmap(img: Image, w: Int, h: Int): Bitmap {
        val plane = img.planes[0]
        val rowPixels = plane.rowStride / plane.pixelStride
        val padded = Bitmap.createBitmap(rowPixels, h, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        if (rowPixels == w) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, w, h)
        padded.recycle()
        return cropped
    }

    private fun saveScreenshot(bmp: Bitmap) {
        val t = try {
            Storage.createImage(this, Storage.newImageName())
        } catch (e: IOException) {
            bmp.recycle()
            RecorderState.event(R.string.err_screenshot)
            return
        }
        var ok = false
        try {
            val out = FileOutputStream(t.fd())
            ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.flush()
        } catch (e: IOException) {
            ok = false
        } finally {
            bmp.recycle()
        }
        if (ok && t.commit()) {
            RecorderState.event(R.string.result_screenshot)
        } else {
            t.discard()
            RecorderState.event(R.string.err_screenshot)
        }
    }

    // ---- Notifications -------------------------------------------------------------------------

    private fun servicePi(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, RecorderService::class.java).setAction(action), Compat.immutableFlags())

    private fun openAppPi(): PendingIntent =
        PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            Compat.immutableFlags()
        )

    private fun screenshotPi(): PendingIntent =
        PendingIntent.getActivity(
            this, 4,
            Intent(this, ScreenshotActivity::class.java)
                .setAction(ACTION_SCREENSHOT)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                ),
            Compat.immutableFlags()
        )

    private fun buildNotification(): Notification {
        val s = RecorderState.current
        val title: Int
        var text: String? = null
        when (s.phase) {
            Phase.STARTING -> {
                title = R.string.notif_starting
                text = getString(R.string.notif_starting_text)
            }
            Phase.RECORDING -> {
                title = if (s.paused) R.string.notif_paused else R.string.notif_recording
                text = if (s.noteRes != 0) getString(s.noteRes) else cfg?.let { c ->
                    getString(
                        R.string.notif_details, c.width, c.height, c.fps,
                        getString(if (c.withAudio) R.string.notif_audio_on else R.string.notif_audio_off)
                    )
                }
            }
            else -> title = R.string.notif_stopping
        }
        // Lock-screen safe version: no details at all.
        val public = Compat.notificationBuilder(this, Compat.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentTitle(getString(R.string.notif_public))
            .build()

        val b = Compat.notificationBuilder(this, Compat.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setColor(0xFFD32F2F.toInt())
            .setContentTitle(getString(title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setPublicVersion(public)
            .setContentIntent(openAppPi())
            .setDeleteIntent(servicePi(ACTION_REPOST, 5)) // Android 14+ lets users swipe it; it comes back

        if (s.phase == Phase.RECORDING && !s.paused) {
            b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - s.elapsedMs())
        } else {
            b.setUsesChronometer(false).setShowWhen(false)
        }
        if (s.phase == Phase.RECORDING) {
            if (Compat.canPause()) {
                if (s.paused) {
                    b.addAction(Compat.notificationAction(this, R.drawable.ic_play, getString(R.string.action_resume), servicePi(ACTION_RESUME, 2)))
                } else {
                    b.addAction(Compat.notificationAction(this, R.drawable.ic_pause, getString(R.string.action_pause), servicePi(ACTION_PAUSE, 2)))
                }
            }
            b.addAction(Compat.notificationAction(this, R.drawable.ic_stop, getString(R.string.action_stop), servicePi(ACTION_STOP, 3)))
            b.addAction(Compat.notificationAction(this, R.drawable.ic_screenshot, getString(R.string.action_screenshot), screenshotPi()))
        } else if (s.phase == Phase.STARTING) {
            b.addAction(Compat.notificationAction(this, R.drawable.ic_close, getString(R.string.action_cancel), servicePi(ACTION_STOP, 3)))
        }
        return b.build()
    }

    private fun updateNotification() {
        if (!RecorderState.current.active) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            nm.notify(NOTIF_ID, buildNotification())
        } catch (e: RuntimeException) {
            // notifications disabled: the in-app controls and system indicator remain
        }
    }

    private fun postResult(titleRes: Int, reasonRes: Int, saved: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val open = PendingIntent.getActivity(
            this, 6,
            Intent(this, if (saved) LibraryActivity::class.java else MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Compat.immutableFlags()
        )
        val public = Compat.notificationBuilder(this, Compat.CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentTitle(getString(titleRes))
            .build()
        val n = Compat.notificationBuilder(this, Compat.CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentTitle(getString(titleRes))
            .setContentText(if (reasonRes != 0 && reasonRes != R.string.note_stopped_user) getString(reasonRes) else null)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setContentIntent(open)
            .build()
        try {
            nm.notify(RESULT_NOTIF_ID, n)
        } catch (e: RuntimeException) {
            // ignore
        }
    }
}
