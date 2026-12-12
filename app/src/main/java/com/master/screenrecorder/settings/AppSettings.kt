package com.master.screenrecorder.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * User settings. Plain, non-sensitive values only (rule: no sensitive data in SharedPreferences).
 * The file is private to the app and excluded from every backup path.
 *
 * Every value is read through an allow-list. Anything outside the list (a corrupted or tampered
 * prefs file) falls back to the default instead of reaching MediaRecorder.
 */
class AppSettings(context: Context) {

    private val p: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ---- Video -----------------------------------------------------------------------------

    var resolution: Int
        get() = pick(p.getInt(K_RES, DEFAULT_RES), RESOLUTIONS, DEFAULT_RES)
        set(v) = putInt(K_RES, pick(v, RESOLUTIONS, DEFAULT_RES))

    var fps: Int
        get() = pick(p.getInt(K_FPS, 30), FPS_VALUES, 30)
        set(v) = putInt(K_FPS, pick(v, FPS_VALUES, 30))

    /** Mbps, 0 = automatic. */
    var bitrateMbps: Int
        get() = pick(p.getInt(K_BITRATE, 0), BITRATES_MBPS, 0)
        set(v) = putInt(K_BITRATE, pick(v, BITRATES_MBPS, 0))

    var codec: String
        get() = pick(p.getString(K_CODEC, CODEC_H264) ?: CODEC_H264, CODECS, CODEC_H264)
        set(v) = putString(K_CODEC, pick(v, CODECS, CODEC_H264))

    var orientation: String
        get() = pick(p.getString(K_ORIENT, ORIENT_AUTO) ?: ORIENT_AUTO, ORIENTATIONS, ORIENT_AUTO)
        set(v) = putString(K_ORIENT, pick(v, ORIENTATIONS, ORIENT_AUTO))

    // ---- Audio -----------------------------------------------------------------------------

    var audio: String
        get() = pick(p.getString(K_AUDIO, AUDIO_NONE) ?: AUDIO_NONE, AUDIO_SOURCES, AUDIO_NONE)
        set(v) = putString(K_AUDIO, pick(v, AUDIO_SOURCES, AUDIO_NONE))

    // ---- Controls --------------------------------------------------------------------------

    var countdown: Int
        get() = pick(p.getInt(K_COUNTDOWN, 3), COUNTDOWNS, 3)
        set(v) = putInt(K_COUNTDOWN, pick(v, COUNTDOWNS, 3))

    var bubble: Boolean
        get() = p.getBoolean(K_BUBBLE, false)
        set(v) = putBool(K_BUBBLE, v)

    var bubbleHidden: Boolean
        get() = p.getBoolean(K_BUBBLE_HIDE, true)
        set(v) = putBool(K_BUBBLE_HIDE, v)

    var shakeToStop: Boolean
        get() = p.getBoolean(K_SHAKE, false)
        set(v) = putBool(K_SHAKE, v)

    var shakeSensitivity: String
        get() = pick(p.getString(K_SHAKE_SENS, SENS_MEDIUM) ?: SENS_MEDIUM, SENSITIVITIES, SENS_MEDIUM)
        set(v) = putString(K_SHAKE_SENS, pick(v, SENSITIVITIES, SENS_MEDIUM))

    /** Minutes, 0 = off. */
    var autoStopMinutes: Int
        get() = pick(p.getInt(K_AUTOSTOP, 0), AUTO_STOP_MINUTES, 0)
        set(v) = putInt(K_AUTOSTOP, pick(v, AUTO_STOP_MINUTES, 0))

    var lowBatteryStop: Boolean
        get() = p.getBoolean(K_LOW_BATT, true)
        set(v) = putBool(K_LOW_BATT, v)

    var pauseOnLock: Boolean
        get() = p.getBoolean(K_PAUSE_LOCK, true)
        set(v) = putBool(K_PAUSE_LOCK, v)

    // ---- Appearance ------------------------------------------------------------------------

    var theme: String
        get() = pick(p.getString(K_THEME, THEME_SYSTEM) ?: THEME_SYSTEM, THEMES, THEME_SYSTEM)
        set(v) = putString(K_THEME, pick(v, THEMES, THEME_SYSTEM))

    var dynamicColor: Boolean
        get() = p.getBoolean(K_DYNAMIC, true)
        set(v) = putBool(K_DYNAMIC, v)

    var trueBlack: Boolean
        get() = p.getBoolean(K_BLACK, false)
        set(v) = putBool(K_BLACK, v)

    // ---- Safety ----------------------------------------------------------------------------

    /** FLAG_SECURE on the library, player and trim screens. Default on (rules file, section 6). */
    var libraryLock: Boolean
        get() = p.getBoolean(K_LIB_LOCK, true)
        set(v) = putBool(K_LIB_LOCK, v)

    // ---- First run -------------------------------------------------------------------------

    var onboarded: Boolean
        get() = p.getBoolean(K_ONBOARDED, false)
        set(v) = putBool(K_ONBOARDED, v)

    var notificationAsked: Boolean
        get() = p.getBoolean(K_NOTIF_ASKED, false)
        set(v) = putBool(K_NOTIF_ASKED, v)

    /** Light mode preset for weak phones: 720p, 30 fps, 4 Mbps, H.264. */
    fun applyLightMode() {
        p.edit()
            .putInt(K_RES, 720)
            .putInt(K_FPS, 30)
            .putInt(K_BITRATE, 4)
            .putString(K_CODEC, CODEC_H264)
            .apply()
    }

    fun isLightMode(): Boolean =
        resolution == 720 && fps == 30 && bitrateMbps == 4 && codec == CODEC_H264

    private fun putInt(k: String, v: Int) = p.edit().putInt(k, v).apply()
    private fun putString(k: String, v: String) = p.edit().putString(k, v).apply()
    private fun putBool(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()

    companion object {
        private const val FILE = "settings"

        /** 0 = Auto (native screen size, limited by the encoder). Others are the short side in pixels. */
        val RESOLUTIONS = listOf(0, 1440, 1080, 720, 480)
        const val DEFAULT_RES = 1080
        val FPS_VALUES = listOf(24, 30, 60)
        val BITRATES_MBPS = listOf(0, 1, 2, 4, 6, 8, 12, 16, 20, 30, 40)
        const val CODEC_H264 = "h264"
        const val CODEC_HEVC = "hevc"
        val CODECS = listOf(CODEC_H264, CODEC_HEVC)
        const val ORIENT_AUTO = "auto"
        const val ORIENT_PORTRAIT = "portrait"
        const val ORIENT_LANDSCAPE = "landscape"
        val ORIENTATIONS = listOf(ORIENT_AUTO, ORIENT_PORTRAIT, ORIENT_LANDSCAPE)
        const val AUDIO_NONE = "none"
        const val AUDIO_MIC = "mic"
        const val AUDIO_INTERNAL = "internal"
        val AUDIO_SOURCES = listOf(AUDIO_NONE, AUDIO_MIC, AUDIO_INTERNAL)
        val COUNTDOWNS = listOf(0, 3, 5)
        const val SENS_LOW = "low"
        const val SENS_MEDIUM = "medium"
        const val SENS_HIGH = "high"
        val SENSITIVITIES = listOf(SENS_LOW, SENS_MEDIUM, SENS_HIGH)
        val AUTO_STOP_MINUTES = listOf(0, 5, 10, 30, 60)
        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        val THEMES = listOf(THEME_SYSTEM, THEME_LIGHT, THEME_DARK)

        /** Battery percentage at or below which recording stops (when not charging). */
        const val LOW_BATTERY_PERCENT = 5

        private const val K_RES = "res"
        private const val K_FPS = "fps"
        private const val K_BITRATE = "bitrate"
        private const val K_CODEC = "codec"
        private const val K_ORIENT = "orientation"
        private const val K_AUDIO = "audio"
        private const val K_COUNTDOWN = "countdown"
        private const val K_BUBBLE = "bubble"
        private const val K_BUBBLE_HIDE = "bubble_hide"
        private const val K_SHAKE = "shake"
        private const val K_SHAKE_SENS = "shake_sens"
        private const val K_AUTOSTOP = "auto_stop"
        private const val K_LOW_BATT = "low_batt"
        private const val K_PAUSE_LOCK = "pause_lock"
        private const val K_THEME = "theme"
        private const val K_DYNAMIC = "dynamic"
        private const val K_BLACK = "black"
        private const val K_LIB_LOCK = "lib_lock"
        private const val K_ONBOARDED = "onboarded"
        private const val K_NOTIF_ASKED = "notif_asked"

        private fun <T> pick(v: T, allowed: List<T>, def: T): T = if (v in allowed) v else def
    }
}
