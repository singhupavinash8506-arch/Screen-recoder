package com.master.screenrecorder.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.master.screenrecorder.BuildConfig
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.recorder.Capabilities
import com.master.screenrecorder.recorder.RecorderState
import com.master.screenrecorder.settings.AppSettings
import com.master.screenrecorder.storage.Storage
import java.io.File
import java.security.MessageDigest

/**
 * Settings, grouped as in the feature plan: Video, Audio, Controls, Storage, Appearance,
 * Safety, About. Every choice comes from an allow-list filtered by what this phone supports.
 */
class SettingsActivity : BaseActivity() {

    private lateinit var list: LinearLayout
    private var caps: Capabilities? = null
    private var waitingForOverlay = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        Compat.applySystemBarPadding(findViewById(R.id.root))
        Ui.tint(findViewById(R.id.toolbar_back), R.attr.appOnSurface)
        setupToolbar(getString(R.string.settings))
        list = findViewById(R.id.list)
        caps = Capabilities.peek()
        build()
        if (caps == null) {
            val app = applicationContext
            Ui.bg({ Capabilities.get(app) }) {
                caps = it
                if (!isFinishing && !isDestroyed) build()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlay) {
            waitingForOverlay = false
            if (Compat.canDrawOverlays(this)) settings.bubble = true
            build()
        }
    }

    private fun hevc() = settings.codec == AppSettings.CODEC_HEVC

    private fun build() {
        list.removeAllViews()
        val c = caps
        val idle = !RecorderState.current.active

        // ---- Video
        header(R.string.sec_video)
        // A preset larger than this screen falls back to the native size; say so.
        val resOpt = settings.resolution
        val resUsable = c == null || resOpt == 0 || c.sizeFor(resOpt, false, hevc()) != null
        val resLabel = if (resUsable) Ui.resolutionLabel(this, resOpt) else getString(R.string.res_auto)
        choice(R.string.set_resolution, resLabel, idle) {
            val opts = c?.supportedResolutions(hevc())?.takeIf { it.isNotEmpty() } ?: listOf(720, 480)
            Ui.choose(this, R.string.set_resolution, opts, settings.resolution, { Ui.resolutionLabel(this, it) }) {
                settings.resolution = it
                build()
            }
        }
        choice(R.string.set_fps, getString(R.string.fps_value, settings.fps), idle) {
            val size = c?.sizeFor(settings.resolution, false, hevc()) ?: c?.sizeFor(720, false, hevc())
            val opts = if (c != null && size != null) c.supportedFps(size, hevc()) else listOf(24, 30)
            Ui.choose(this, R.string.set_fps, opts, settings.fps, { getString(R.string.fps_value, it) }) {
                settings.fps = it
                build()
            }
        }
        choice(R.string.set_bitrate, bitrateLabel(settings.bitrateMbps), idle) {
            val opts = c?.supportedBitratesMbps(hevc()) ?: AppSettings.BITRATES_MBPS
            Ui.choose(this, R.string.set_bitrate, opts, settings.bitrateMbps, { bitrateLabel(it) }) {
                settings.bitrateMbps = it
                build()
            }
        }
        val hevcOk = c?.hevcAvailable == true
        choice(
            R.string.set_codec,
            if (!hevcOk) getString(R.string.codec_hevc_unsupported) else codecLabel(settings.codec),
            idle && hevcOk
        ) {
            Ui.choose(this, R.string.set_codec, AppSettings.CODECS, settings.codec, { codecLabel(it) }) {
                settings.codec = it
                build()
            }
        }
        choice(R.string.set_orientation, orientationLabel(settings.orientation), idle) {
            Ui.choose(this, R.string.set_orientation, AppSettings.ORIENTATIONS, settings.orientation, { orientationLabel(it) }) {
                settings.orientation = it
                build()
            }
        }
        action(
            R.string.set_light_mode,
            getString(if (settings.isLightMode()) R.string.light_mode_on else R.string.light_mode_summary),
            idle
        ) {
            settings.applyLightMode()
            Ui.toast(this, R.string.light_mode_applied)
            build()
        }

        // ---- Audio
        header(R.string.sec_audio)
        choice(R.string.set_audio, Ui.audioLabel(this, settings.audio), idle) {
            val opts = ArrayList<String>()
            opts += AppSettings.AUDIO_NONE
            opts += AppSettings.AUDIO_MIC
            if (Compat.canInternalAudio()) opts += AppSettings.AUDIO_INTERNAL
            Ui.choose(this, R.string.set_audio, opts, settings.audio, { Ui.audioLabel(this, it) }) {
                settings.audio = it
                build()
            }
        }
        info(
            R.string.audio_info_title,
            getString(if (Compat.canInternalAudio()) R.string.audio_info else R.string.audio_info_old)
        )

        // ---- Controls
        header(R.string.sec_controls)
        choice(R.string.set_countdown, Ui.countdownLabel(this, settings.countdown), true) {
            Ui.choose(this, R.string.set_countdown, AppSettings.COUNTDOWNS, settings.countdown, { Ui.countdownLabel(this, it) }) {
                settings.countdown = it
                build()
            }
        }
        toggle(R.string.set_bubble, getString(R.string.set_bubble_summary), settings.bubble && Compat.canDrawOverlays(this), idle) { on ->
            if (on && !Compat.canDrawOverlays(this)) {
                val i = Compat.overlaySettingsIntent(this)
                if (i != null) {
                    waitingForOverlay = true
                    try {
                        startActivity(i)
                    } catch (e: ActivityNotFoundException) {
                        waitingForOverlay = false
                        Ui.toast(this, R.string.overlay_unavailable)
                    }
                }
                false
            } else {
                settings.bubble = on
                on
            }
        }
        toggle(R.string.set_bubble_hide, getString(R.string.set_bubble_hide_summary), settings.bubbleHidden, idle) {
            settings.bubbleHidden = it
            it
        }
        toggle(R.string.set_shake, getString(R.string.set_shake_summary), settings.shakeToStop, idle) {
            settings.shakeToStop = it
            build()
            it
        }
        if (settings.shakeToStop) {
            choice(R.string.set_shake_sens, sensLabel(settings.shakeSensitivity), idle) {
                Ui.choose(this, R.string.set_shake_sens, AppSettings.SENSITIVITIES, settings.shakeSensitivity, { sensLabel(it) }) {
                    settings.shakeSensitivity = it
                    build()
                }
            }
        }
        choice(R.string.set_auto_stop, autoStopLabel(settings.autoStopMinutes), idle) {
            Ui.choose(this, R.string.set_auto_stop, AppSettings.AUTO_STOP_MINUTES, settings.autoStopMinutes, { autoStopLabel(it) }) {
                settings.autoStopMinutes = it
                build()
            }
        }
        toggle(
            R.string.set_low_battery,
            getString(R.string.set_low_battery_summary, AppSettings.LOW_BATTERY_PERCENT),
            settings.lowBatteryStop, idle
        ) {
            settings.lowBatteryStop = it
            it
        }
        if (Compat.canPause()) {
            toggle(R.string.set_pause_lock, getString(R.string.set_pause_lock_summary), settings.pauseOnLock, idle) {
                settings.pauseOnLock = it
                it
            }
        }
        info(R.string.set_tile, getString(R.string.set_tile_summary))

        // ---- Storage
        header(R.string.sec_storage)
        info(
            R.string.set_location,
            getString(if (Compat.usesMediaStore()) R.string.location_mediastore else R.string.location_private)
        )
        info(R.string.set_naming, getString(R.string.naming_summary))
        action(R.string.set_cleanup, getString(R.string.set_cleanup_summary), idle) {
            val app = applicationContext
            Ui.bg({ if (RecorderState.current.active) 0 else Storage.cleanupOrphans(app) }) { n ->
                Ui.toast(this, resources.getQuantityString(R.plurals.cleanup_done, n ?: 0, n ?: 0))
            }
        }

        // ---- Appearance
        header(R.string.sec_appearance)
        choice(R.string.set_theme, themeLabel(settings.theme), true) {
            Ui.choose(this, R.string.set_theme, AppSettings.THEMES, settings.theme, { themeLabel(it) }) {
                settings.theme = it
                recreate()
            }
        }
        if (Compat.canDynamicColor()) {
            toggle(R.string.set_dynamic, getString(R.string.set_dynamic_summary), settings.dynamicColor, true) {
                settings.dynamicColor = it
                recreate()
                it
            }
        }
        toggle(R.string.set_black, getString(R.string.set_black_summary), settings.trueBlack, true) {
            settings.trueBlack = it
            recreate()
            it
        }
        info(R.string.set_language, getString(R.string.language_summary))

        // ---- Safety
        header(R.string.sec_safety)
        toggle(R.string.set_lock, getString(R.string.set_lock_summary), settings.libraryLock, true) {
            settings.libraryLock = it
            it
        }
        info(R.string.notice_protected_title, getString(R.string.notice_protected))
        info(R.string.notice_law_title, getString(R.string.notice_law))

        // ---- About
        header(R.string.sec_about)
        info(R.string.about_version, BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
        val certRow = info(R.string.about_cert, getString(R.string.computing))
        val app = applicationContext
        Ui.bg({ Compat.signingCertSha256(app) }) { certRow.text = it ?: getString(R.string.unknown) }
        lateinit var apkRow: TextView
        apkRow = action(R.string.about_apk_hash, getString(R.string.about_apk_hash_tap), true) {
            apkRow.text = getString(R.string.computing)
            Ui.bg({ apkSha256() }) { apkRow.text = it ?: getString(R.string.unknown) }
        }
        info(R.string.about_verify, getString(R.string.about_verify_summary))
        info(R.string.about_privacy, getString(R.string.privacy_statement))
        action(R.string.about_battery_help, getString(R.string.about_battery_help_summary), true) {
            startActivity(Intent(this, HelpActivity::class.java))
        }
        action(R.string.about_onboarding, getString(R.string.about_onboarding_summary), true) {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
        info(R.string.about_oss, getString(R.string.oss_notice))
    }

    private fun apkSha256(): String? = try {
        val md = MessageDigest.getInstance("SHA-256")
        File(applicationInfo.sourceDir).inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    } catch (e: Exception) {
        null
    }

    // ---- Row builders ------------------------------------------------------------------------

    private fun header(title: Int) {
        val tv = TextView(this, null, 0, R.style.Widget_App_SectionHeader)
        tv.setText(title)
        tv.isFocusable = false
        list.addView(tv)
    }

    private fun row(title: Int, summary: String, enabled: Boolean): View {
        val v = LayoutInflater.from(this).inflate(R.layout.row_setting, list, false)
        v.findViewById<TextView>(R.id.row_title).setText(title)
        v.findViewById<TextView>(R.id.row_summary).text = summary
        v.isEnabled = enabled
        v.alpha = if (enabled) 1f else 0.5f
        list.addView(v)
        return v
    }

    private fun choice(title: Int, summary: String, enabled: Boolean, onClick: () -> Unit) {
        val v = row(title, summary, enabled)
        if (enabled) v.setOnClickListener { onClick() }
    }

    private fun action(title: Int, summary: String, enabled: Boolean, onClick: () -> Unit): TextView {
        val v = row(title, summary, enabled)
        if (enabled) v.setOnClickListener { onClick() }
        return v.findViewById(R.id.row_summary)
    }

    private fun info(title: Int, summary: String): TextView {
        val v = row(title, summary, true)
        v.isClickable = false
        v.background = null
        return v.findViewById(R.id.row_summary)
    }

    /** [onChange] returns the state the switch should show afterwards. */
    private fun toggle(title: Int, summary: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Boolean) {
        val v = row(title, summary, enabled)
        val sw = v.findViewById<Switch>(R.id.row_switch)
        sw.visibility = View.VISIBLE
        sw.isChecked = checked
        sw.isEnabled = enabled
        v.contentDescription = null
        updateToggleA11y(v, title, sw.isChecked)
        if (enabled) {
            v.setOnClickListener {
                val shown = onChange(!sw.isChecked)
                if (!isFinishing && sw.isAttachedToWindow) {
                    sw.isChecked = shown
                    updateToggleA11y(v, title, shown)
                }
            }
        }
    }

    private fun updateToggleA11y(v: View, title: Int, on: Boolean) {
        v.contentDescription = getString(title) + ", " + getString(if (on) R.string.state_on else R.string.state_off)
    }

    // ---- Labels ------------------------------------------------------------------------------

    private fun bitrateLabel(mbps: Int) = if (mbps == 0) getString(R.string.bitrate_auto) else getString(R.string.mbps, mbps)
    private fun codecLabel(c: String) = getString(if (c == AppSettings.CODEC_HEVC) R.string.codec_hevc else R.string.codec_h264)
    private fun orientationLabel(o: String) = getString(
        when (o) {
            AppSettings.ORIENT_PORTRAIT -> R.string.orient_portrait
            AppSettings.ORIENT_LANDSCAPE -> R.string.orient_landscape
            else -> R.string.orient_auto
        }
    )
    private fun sensLabel(s: String) = getString(
        when (s) {
            AppSettings.SENS_LOW -> R.string.sens_low
            AppSettings.SENS_HIGH -> R.string.sens_high
            else -> R.string.sens_medium
        }
    )
    private fun autoStopLabel(m: Int) = if (m == 0) getString(R.string.off) else getString(R.string.minutes, m)
    private fun themeLabel(t: String) = getString(
        when (t) {
            AppSettings.THEME_LIGHT -> R.string.theme_light
            AppSettings.THEME_DARK -> R.string.theme_dark
            else -> R.string.theme_system
        }
    )
}
