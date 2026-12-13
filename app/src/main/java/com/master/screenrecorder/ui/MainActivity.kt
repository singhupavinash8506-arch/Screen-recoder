package com.master.screenrecorder.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.recorder.Capabilities
import com.master.screenrecorder.recorder.RecorderService
import com.master.screenrecorder.recorder.RecorderState
import com.master.screenrecorder.recorder.RecorderState.Phase
import com.master.screenrecorder.recorder.RecordingConfig
import com.master.screenrecorder.settings.AppSettings
import com.master.screenrecorder.storage.MediaItem
import com.master.screenrecorder.storage.Storage

/**
 * Main screen and the only exported component (launcher).
 *
 * Recording starts ONLY here: the user taps Record, then the system consent dialog appears,
 * and only its RESULT_OK result is handed to RecorderService once. Launcher shortcuts and any
 * other incoming intent can at most highlight the button.
 */
class MainActivity : BaseActivity() {

    companion object {
        const val ACTION_SHORTCUT_RECORD = "com.master.screenrecorder.action.SHORTCUT_RECORD"
        const val ACTION_SHORTCUT_LIBRARY = "com.master.screenrecorder.action.SHORTCUT_LIBRARY"
        private const val REQ_CAPTURE = 10
        private const val REQ_PERMS = 11
        private const val MAX_RECENT = 8

        /** Orphan cleanup runs once per process, never while recording. */
        @Volatile
        private var cleanedUp = false
    }

    private lateinit var record: RecordButton
    private lateinit var status: TextView
    private lateinit var statusDetail: TextView
    private lateinit var countdown: TextView
    private lateinit var pauseBtn: TextView
    private lateinit var banner: TextView
    private lateinit var chipAudio: TextView
    private lateinit var chipRes: TextView
    private lateinit var chipCountdown: TextView
    private lateinit var estimate: TextView
    private lateinit var recentStrip: LinearLayout
    private lateinit var recentEmpty: TextView

    private var lastEventId = 0
    private var lastPhase = Phase.IDLE
    private var consentPending = false
    private var pendingStart = false
    private var micRequested = false
    private var countdownEnd = 0L
    private var configSummary: String? = null

    private val listener: (RecorderState.Snapshot) -> Unit = { render(it) }

    /** Updates the elapsed time. Runs only while a recording is active (no idle redraws). */
    private val ticker = object : Runnable {
        override fun run() {
            val s = RecorderState.current
            renderTime(s)
            if (s.phase == Phase.RECORDING && !s.paused) Ui.main.postDelayed(this, 500L)
        }
    }

    private fun updateTicker(s: RecorderState.Snapshot) {
        Ui.main.removeCallbacks(ticker)
        if (started && s.phase == Phase.RECORDING && !s.paused) Ui.main.postDelayed(ticker, 500L)
    }

    private var started = false

    private fun TextView.setIfChanged(t: CharSequence) {
        if (text.toString() != t.toString()) text = t
    }

    private val countdownTick = object : Runnable {
        override fun run() {
            val left = countdownEnd - SystemClock.elapsedRealtime()
            if (left <= 250L) {
                countdown.visibility = View.GONE
                // Get out of the way so the user's screen, not this app, is recorded.
                moveTaskToBack(true)
                return
            }
            val sec = String.format(java.util.Locale.getDefault(), "%d", (left + 999) / 1000)
            if (countdown.text.toString() != sec) {
                countdown.text = sec
                if (Compat.animationsEnabled(this@MainActivity)) {
                    countdown.scaleX = 1.25f
                    countdown.scaleY = 1.25f
                    countdown.animate().scaleX(1f).scaleY(1f).setDuration(300).start()
                }
            }
            Ui.main.postDelayed(this, 100L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Compat.applySystemBarPadding(findViewById(R.id.content))

        record = findViewById(R.id.record)
        status = findViewById(R.id.status)
        statusDetail = findViewById(R.id.status_detail)
        countdown = findViewById(R.id.countdown)
        pauseBtn = findViewById(R.id.btn_pause)
        banner = findViewById(R.id.banner)
        chipAudio = findViewById(R.id.chip_audio)
        chipRes = findViewById(R.id.chip_resolution)
        chipCountdown = findViewById(R.id.chip_countdown)
        estimate = findViewById(R.id.estimate)
        recentStrip = findViewById(R.id.recent_strip)
        recentEmpty = findViewById(R.id.recent_empty)

        Ui.tint(findViewById<ImageButton>(R.id.btn_library), R.attr.appOnSurface)
        Ui.tint(findViewById<ImageButton>(R.id.btn_settings), R.attr.appOnSurface)
        Ui.setStartIcon(findViewById(R.id.notice_protected), R.drawable.ic_lock, R.attr.appOnSurfaceVariant)
        Ui.setStartIcon(findViewById(R.id.notice_law), R.drawable.ic_info, R.attr.appOnSurfaceVariant)
        Ui.setStartIcon(findViewById(R.id.notice_offline), R.drawable.ic_cloud_off, R.attr.appOnSurfaceVariant)

        record.setOnClickListener { onRecordClicked() }
        record.onObscuredTouch = { Ui.toast(this, R.string.err_obscured) }
        pauseBtn.setOnClickListener {
            val s = RecorderState.current
            RecorderService.send(this, if (s.paused) RecorderService.ACTION_RESUME else RecorderService.ACTION_PAUSE)
        }
        findViewById<View>(R.id.btn_library).setOnClickListener { openLibrary() }
        findViewById<View>(R.id.btn_see_all).setOnClickListener { openLibrary() }
        findViewById<View>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        chipAudio.setOnClickListener { pickAudio() }
        chipRes.setOnClickListener { pickResolution() }
        chipCountdown.setOnClickListener { pickCountdown() }

        lastEventId = RecorderState.current.eventId
        lastPhase = RecorderState.current.phase
        record.setRecording(lastPhase == Phase.STARTING || lastPhase == Phase.RECORDING, animate = false)

        if (!settings.onboarded) startActivity(Intent(this, OnboardingActivity::class.java))
        handleIntent(intent)

        if (!cleanedUp && !RecorderState.current.active) {
            cleanedUp = true
            val app = applicationContext
            val cutoff = System.currentTimeMillis()
            Ui.bg { if (!RecorderState.current.active) Storage.cleanupOrphans(app, cutoff) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Allow-listed actions only. None of them starts a recording. */
    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            ACTION_SHORTCUT_RECORD -> {
                record.highlight()
                Ui.toast(this, R.string.shortcut_hint)
            }
            ACTION_SHORTCUT_LIBRARY -> openLibrary()
            else -> Unit // MAIN or anything unknown: just show the screen
        }
    }

    override fun onStart() {
        super.onStart()
        lastEventId = RecorderState.current.eventId
        started = true
        RecorderState.observe(listener)
        refreshChips()
        refreshRecent()
    }

    override fun onResume() {
        super.onResume()
        refreshBanner()
    }

    override fun onStop() {
        started = false
        RecorderState.unobserve(listener)
        Ui.main.removeCallbacks(ticker)
        Ui.main.removeCallbacks(countdownTick)
        countdown.visibility = View.GONE
        super.onStop()
    }

    // ---- Record flow -------------------------------------------------------------------------

    private fun onRecordClicked() {
        when (RecorderState.current.phase) {
            Phase.IDLE -> beginStart()
            Phase.STARTING, Phase.RECORDING -> RecorderService.send(this, RecorderService.ACTION_STOP)
            Phase.STOPPING -> Unit
        }
    }

    /** Pre-checks, then permissions (only what the chosen options need), then system consent. */
    private fun beginStart() {
        if (consentPending) return
        if (Storage.freeBytes(this) < Storage.MIN_FREE_TO_START) {
            Ui.dialog(this).setTitle(R.string.err_storage_low_title).setMessage(R.string.err_storage_low)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val needed = ArrayList<String>()
        if (settings.audio != AppSettings.AUDIO_NONE && !Compat.hasMicPermission(this) && !micRequested) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        val notif = Compat.notificationPermissionName()
        if (notif != null && !Compat.hasNotificationPermission(this) && !settings.notificationAsked) {
            settings.notificationAsked = true
            needed += notif
        }
        if (needed.isNotEmpty() && Compat.hasRuntimePermissions()) {
            if (Manifest.permission.RECORD_AUDIO in needed) micRequested = true
            pendingStart = true
            Compat.requestPermissions(this, needed.toTypedArray(), REQ_PERMS)
            return
        }
        micRequested = false
        if (settings.audio != AppSettings.AUDIO_NONE && !Compat.hasMicPermission(this)) {
            settings.audio = AppSettings.AUDIO_NONE
            refreshChips()
            Ui.toast(this, R.string.mic_denied)
        }
        if (Compat.thermalStatus(this) >= Compat.THERMAL_SEVERE && !settings.isLightMode()) {
            Ui.dialog(this).setTitle(R.string.thermal_title).setMessage(R.string.thermal_message)
                .setPositiveButton(R.string.use_light_mode) { _, _ ->
                    settings.applyLightMode()
                    refreshChips()
                    requestConsent()
                }
                .setNegativeButton(R.string.record_anyway) { _, _ -> requestConsent() }
                .show()
            return
        }
        requestConsent()
    }

    private fun requestConsent() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mpm == null) {
            Ui.toast(this, R.string.err_no_capture)
            return
        }
        consentPending = true
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
        } catch (e: ActivityNotFoundException) {
            consentPending = false
            Ui.toast(this, R.string.err_no_capture)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQ_CAPTURE) {
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        consentPending = false
        if (resultCode != RESULT_OK || data == null) {
            Ui.toast(this, R.string.consent_denied)
            return
        }
        if (RecorderState.current.active) return
        // One-time hand-off of the fresh consent to the service. Nothing here keeps a reference.
        try {
            startService(RecorderService.startIntent(this, resultCode, data))
        } catch (e: RuntimeException) {
            Ui.toast(this, R.string.err_start)
            return
        }
        Compat.hapticConfirm(record)
        val secs = settings.countdown
        if (secs > 0) {
            countdownEnd = SystemClock.elapsedRealtime() + secs * 1000L
            countdown.text = ""
            countdown.visibility = View.VISIBLE
            Ui.main.post(countdownTick)
        } else {
            moveTaskToBack(true)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        refreshBanner()
        if (pendingStart) {
            pendingStart = false
            beginStart()
        }
    }

    // ---- Rendering ---------------------------------------------------------------------------

    private fun render(s: RecorderState.Snapshot) {
        val active = s.phase == Phase.STARTING || s.phase == Phase.RECORDING
        record.setRecording(active)
        record.isEnabled = s.phase != Phase.STOPPING
        record.contentDescription = getString(if (active) R.string.cd_record_stop else R.string.cd_record_start)

        val showPause = s.phase == Phase.RECORDING && Compat.canPause()
        pauseBtn.visibility = if (showPause) View.VISIBLE else View.INVISIBLE
        pauseBtn.setText(if (s.paused) R.string.action_resume else R.string.action_pause)
        Ui.setStartIcon(pauseBtn, if (s.paused) R.drawable.ic_play else R.drawable.ic_pause, R.attr.appOnPrimaryContainer)

        val idle = s.phase == Phase.IDLE
        for (c in listOf(chipAudio, chipRes, chipCountdown)) {
            c.isEnabled = idle
            c.alpha = if (idle) 1f else 0.5f
        }
        if (idle) {
            countdown.visibility = View.GONE
            Ui.main.removeCallbacks(countdownTick)
        }
        renderTime(s)
        updateTicker(s)

        if (s.phase != lastPhase) {
            if (s.phase == Phase.RECORDING || (s.phase == Phase.IDLE && lastPhase != Phase.STARTING)) Compat.hapticConfirm(record)
            if (s.phase == Phase.IDLE) {
                refreshRecent()
                refreshChips()
            }
            lastPhase = s.phase
        }
        if (s.eventId != lastEventId) {
            lastEventId = s.eventId
            if (s.eventRes != 0) {
                val reason = if (s.phase == Phase.IDLE && s.noteRes != 0 && s.noteRes != R.string.note_stopped_user) {
                    " " + getString(s.noteRes)
                } else {
                    ""
                }
                Ui.toast(this, getString(s.eventRes) + reason)
                if (s.eventRes == R.string.result_screenshot) refreshRecent()
            }
        }
    }

    private fun renderTime(s: RecorderState.Snapshot) {
        when (s.phase) {
            Phase.IDLE -> {
                status.setIfChanged(getString(R.string.status_ready))
                statusDetail.setIfChanged(configSummary ?: "")
            }
            Phase.STARTING -> {
                status.setIfChanged(getString(R.string.status_starting))
                statusDetail.setIfChanged(getString(R.string.status_starting_detail))
            }
            Phase.RECORDING -> {
                val t = Ui.duration(s.elapsedMs())
                status.setIfChanged(if (s.paused) getString(R.string.status_paused, t) else t)
                statusDetail.setIfChanged(if (s.noteRes != 0) getString(s.noteRes) else getString(R.string.status_recording_detail))
            }
            Phase.STOPPING -> {
                status.setIfChanged(getString(R.string.status_saving))
                statusDetail.setIfChanged("")
            }
        }
    }

    private fun refreshBanner() {
        val msg: Int = when {
            Compat.needsNotificationPermission() && !Compat.hasNotificationPermission(this) && settings.notificationAsked ->
                R.string.banner_notifications_off
            !Compat.usesMediaStore() -> R.string.banner_legacy_storage
            else -> 0
        }
        if (msg == 0) {
            banner.visibility = View.GONE
            return
        }
        banner.setText(msg)
        Ui.setStartIcon(banner, R.drawable.ic_info, R.attr.appOnWarningContainer)
        banner.visibility = View.VISIBLE
        banner.setOnClickListener {
            if (msg == R.string.banner_notifications_off) openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        val i = if (Compat.needsNotificationPermission()) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            return
        }
        try {
            startActivity(i)
        } catch (e: ActivityNotFoundException) {
            // no settings screen on this device
        }
    }

    // ---- Quick toggles -----------------------------------------------------------------------

    private fun refreshChips() {
        val a = settings.audio
        chipAudio.text = Ui.audioLabel(this, a)
        chipAudio.contentDescription = getString(R.string.cd_chip_audio, chipAudio.text)
        Ui.setStartIcon(
            chipAudio, when (a) {
                AppSettings.AUDIO_MIC -> R.drawable.ic_mic
                AppSettings.AUDIO_INTERNAL -> R.drawable.ic_volume
                else -> R.drawable.ic_mic_off
            }
        )
        chipRes.text = Ui.resolutionLabel(this, settings.resolution)
        chipRes.contentDescription = getString(R.string.cd_chip_resolution, chipRes.text)
        Ui.setStartIcon(chipRes, R.drawable.ic_hd)
        chipCountdown.text = Ui.countdownLabel(this, settings.countdown)
        chipCountdown.contentDescription = getString(R.string.cd_chip_countdown, chipCountdown.text)
        Ui.setStartIcon(chipCountdown, R.drawable.ic_timer)
        refreshEstimate()
    }

    /** Resolves the real config off the main thread (encoder probe) and shows size/time estimates. */
    private fun refreshEstimate() {
        val app = applicationContext
        val s = settings
        Ui.bg({
            val caps = Capabilities.get(app)
            val cfg = RecordingConfig.resolve(app, s, caps)
            Pair(cfg, Storage.freeBytes(app))
        }) { r ->
            if (isFinishing || isDestroyed) return@bg
            val cfg = r?.first
            if (cfg == null) {
                configSummary = getString(R.string.err_no_encoder)
                estimate.text = ""
            } else {
                configSummary = getString(
                    R.string.config_summary, cfg.width, cfg.height, cfg.fps,
                    if (cfg.hevc) "H.265" else "H.264", Ui.audioLabel(this, cfg.audio)
                )
                // The chosen preset may be larger than this screen; show what will really be used.
                val opt = s.resolution
                if (opt != 0 && minOf(cfg.width, cfg.height) < opt * 0.9) {
                    chipRes.text = getString(R.string.res_auto)
                    chipRes.contentDescription = getString(R.string.cd_chip_resolution, chipRes.text)
                }
                val perMin = RecordingConfig.bytesPerMinute(cfg.bitrate, cfg.withAudio)
                val usable = (r.second - Storage.MIN_FREE_DURING).coerceAtLeast(0)
                val minutes = if (perMin > 0) usable / perMin else 0
                estimate.text = getString(R.string.estimate, Ui.size(this, perMin), Ui.minutesLeft(this, minutes))
            }
            if (!RecorderState.current.active) statusDetail.text = configSummary
        }
    }

    private fun pickAudio() {
        val options = ArrayList<String>()
        options += AppSettings.AUDIO_NONE
        options += AppSettings.AUDIO_MIC
        if (Compat.canInternalAudio()) options += AppSettings.AUDIO_INTERNAL
        Ui.choose(this, R.string.pick_audio, options, settings.audio, { Ui.audioLabel(this, it) }) {
            settings.audio = it
            micRequested = false
            refreshChips()
            if (it == AppSettings.AUDIO_INTERNAL) {
                Ui.dialog(this).setTitle(R.string.audio_internal).setMessage(R.string.internal_audio_note)
                    .setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    private fun pickResolution() {
        val app = applicationContext
        val hevc = settings.codec == AppSettings.CODEC_HEVC
        Ui.bg({ Capabilities.get(app).supportedResolutions(hevc) }) { list ->
            if (isFinishing || isDestroyed) return@bg
            val options = list?.takeIf { it.isNotEmpty() } ?: listOf(720, 480)
            Ui.choose(this, R.string.pick_resolution, options, settings.resolution, { Ui.resolutionLabel(this, it) }) {
                settings.resolution = it
                refreshChips()
            }
        }
    }

    private fun pickCountdown() {
        Ui.choose(this, R.string.pick_countdown, AppSettings.COUNTDOWNS, settings.countdown, { Ui.countdownLabel(this, it) }) {
            settings.countdown = it
            refreshChips()
        }
    }

    // ---- Recent strip ------------------------------------------------------------------------

    private fun refreshRecent() {
        val app = applicationContext
        Ui.bg({ Storage.list(app).take(MAX_RECENT) }) { items ->
            if (isFinishing || isDestroyed) return@bg
            recentStrip.removeAllViews()
            val list = items ?: emptyList()
            recentEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            val inflater = LayoutInflater.from(this)
            for (item in list) {
                val v = inflater.inflate(R.layout.item_recent, recentStrip, false)
                v.clipToOutline = true
                val thumb = v.findViewById<ImageView>(R.id.thumb)
                val label = v.findViewById<TextView>(R.id.label)
                label.text = if (item.isVideo) Ui.duration(item.durationMs) else getString(R.string.label_image)
                if (item.isVideo && item.durationMs <= 0) label.visibility = View.GONE
                v.contentDescription = getString(
                    if (item.isVideo) R.string.cd_open_video else R.string.cd_open_image, item.name
                )
                Ui.loadThumb(thumb, item)
                v.setOnClickListener { openItem(item) }
                recentStrip.addView(v)
            }
        }
    }

    private fun openItem(item: MediaItem) {
        startActivity(Storage.putItem(Intent(this, PlayerActivity::class.java), item))
    }

    private fun openLibrary() {
        startActivity(Intent(this, LibraryActivity::class.java))
    }
}
