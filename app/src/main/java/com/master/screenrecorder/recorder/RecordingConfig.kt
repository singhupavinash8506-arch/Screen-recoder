package com.master.screenrecorder.recorder

import android.content.Context
import com.master.screenrecorder.Compat
import com.master.screenrecorder.settings.AppSettings
import com.master.screenrecorder.storage.Storage
import kotlin.math.max
import kotlin.math.min

/** Settings resolved against the device for one recording. Every number comes from an allow-list. */
data class RecordingConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val hevc: Boolean,
    val audio: String,
    val dpi: Int,
    val countdownSec: Int,
    val autoStopMs: Long,
    val maxFileBytes: Long
) {
    val withAudio: Boolean get() = audio != AppSettings.AUDIO_NONE
    val audioBitrate: Int get() = if (withAudio) AUDIO_BITRATE else 0

    companion object {
        const val AUDIO_BITRATE = 128_000
        /** Many MP4 writers use 32-bit offsets; stay below 4 GiB. */
        private const val MAX_FILE = 3_900L * 1024 * 1024

        /** Blocking (capability probe). Returns null when no encoder can record at all. */
        fun resolve(ctx: Context, s: AppSettings, caps: Capabilities): RecordingConfig? {
            if (!caps.hasAnyEncoder && caps.sizeFor(720, false, false) == null) return null
            val hevc = s.codec == AppSettings.CODEC_HEVC && caps.hevcAvailable
            val display = Compat.displaySize(ctx)
            val landscape = when (s.orientation) {
                AppSettings.ORIENT_PORTRAIT -> false
                AppSettings.ORIENT_LANDSCAPE -> true
                else -> display.x > display.y
            }
            val size = caps.sizeFor(s.resolution, landscape, hevc)
                ?: caps.sizeFor(1080, landscape, hevc)
                ?: caps.sizeFor(720, landscape, hevc)
                ?: caps.sizeFor(480, landscape, hevc)
                ?: caps.sizeFor(0, landscape, hevc) // small screens: native size, never upscaled
                ?: return null
            val fps = if (caps.supportsFps(size, s.fps, hevc)) s.fps else 30
            val bitrate = if (s.bitrateMbps == 0) {
                caps.autoBitrate(size, fps, hevc)
            } else {
                caps.clampBitrate(s.bitrateMbps * 1_000_000, hevc)
            }
            var audio = s.audio
            if (audio == AppSettings.AUDIO_INTERNAL && !Compat.canInternalAudio()) audio = AppSettings.AUDIO_NONE
            if (audio != AppSettings.AUDIO_NONE && !Compat.hasMicPermission(ctx)) audio = AppSettings.AUDIO_NONE
            val free = Storage.freeBytes(ctx) - Storage.MIN_FREE_DURING
            return RecordingConfig(
                width = size.width,
                height = size.height,
                fps = fps,
                bitrate = bitrate,
                hevc = hevc,
                audio = audio,
                dpi = Compat.densityDpi(ctx),
                countdownSec = s.countdown,
                autoStopMs = s.autoStopMinutes * 60_000L,
                maxFileBytes = max(16L * 1024 * 1024, min(free, MAX_FILE))
            )
        }

        /** Rough bytes per minute for the size estimate on the main screen. */
        fun bytesPerMinute(videoBitrate: Int, withAudio: Boolean): Long =
            (videoBitrate.toLong() + if (withAudio) AUDIO_BITRATE else 0) * 60L / 8L
    }
}
