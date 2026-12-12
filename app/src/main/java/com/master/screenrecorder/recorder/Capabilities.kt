package com.master.screenrecorder.recorder

import android.content.Context
import android.media.CamcorderProfile
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import com.master.screenrecorder.Compat
import com.master.screenrecorder.settings.AppSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What this phone's video encoder can do, detected at runtime with MediaCodecList
 * (CamcorderProfile is only a fallback hint). Built off the main thread and cached.
 * Holds no Context.
 */
class Capabilities private constructor(
    /** Display size in its natural portrait form: short side x long side. */
    val shortSide: Int,
    val longSide: Int,
    private val avc: Encoder?,
    private val hevc: Encoder?
) {

    class Encoder(val name: String, val caps: MediaCodecInfo.VideoCapabilities)

    val hasAnyEncoder: Boolean get() = avc != null || hevc != null
    val hevcAvailable: Boolean get() = hevc != null && Compat.canHevc()

    private fun encoder(hevcWanted: Boolean): Encoder? = if (hevcWanted && hevcAvailable) hevc else avc ?: hevc

    /**
     * Video size for a resolution option ([AppSettings.RESOLUTIONS]) in the given orientation,
     * aligned and shrunk until the encoder accepts it. Null when the option makes no sense here.
     */
    fun sizeFor(option: Int, landscape: Boolean, hevcWanted: Boolean): Size? {
        val enc = encoder(hevcWanted) ?: return fallbackSize(option, landscape)
        val target = if (option == 0) shortSide else option
        if (target > shortSide) return null // never upscale
        val scale = target.toDouble() / shortSide
        var s = (shortSide * scale).roundToInt()
        var l = (longSide * scale).roundToInt()
        val c = enc.caps
        // Shrink in 5% steps until the encoder accepts the size (some phones cap at 1920 or 2048).
        repeat(30) {
            val w = align(if (landscape) l else s, c.widthAlignment)
            val h = align(if (landscape) s else l, c.heightAlignment)
            if (w > 0 && h > 0 && c.isSizeSupported(w, h)) return Size(w, h)
            s = (s * 0.95).roundToInt()
            l = (l * 0.95).roundToInt()
            if (s < 240) return null
        }
        return null
    }

    /** Options from the allow-list that this phone can actually record. */
    fun supportedResolutions(hevcWanted: Boolean): List<Int> =
        AppSettings.RESOLUTIONS.filter { opt ->
            val size = sizeFor(opt, false, hevcWanted) ?: return@filter false
            // "1440p" must really be close to 1440, not shrunk to 1080 by the encoder limit.
            opt == 0 || min(size.width, size.height) >= opt * 0.9
        }

    fun supportsFps(size: Size, fps: Int, hevcWanted: Boolean): Boolean {
        val enc = encoder(hevcWanted) ?: return fps <= 30
        return try {
            enc.caps.areSizeAndRateSupported(size.width, size.height, fps.toDouble())
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    fun supportedFps(size: Size, hevcWanted: Boolean): List<Int> =
        AppSettings.FPS_VALUES.filter { it <= 30 || supportsFps(size, it, hevcWanted) }

    fun maxBitrate(hevcWanted: Boolean): Int = encoder(hevcWanted)?.caps?.bitrateRange?.upper ?: 20_000_000

    fun supportedBitratesMbps(hevcWanted: Boolean): List<Int> {
        val max = maxBitrate(hevcWanted)
        return AppSettings.BITRATES_MBPS.filter { it == 0 || it * 1_000_000 <= max }
    }

    /** Smart default: about 0.12 bits per pixel per frame for screen content (x0.6 for HEVC). */
    fun autoBitrate(size: Size, fps: Int, hevc: Boolean): Int {
        var bps = (size.width.toDouble() * size.height * fps * 0.12).toInt()
        if (hevc) bps = (bps * 0.6).toInt()
        bps = max(1_000_000, min(bps, 40_000_000))
        return min(bps, maxBitrate(hevc))
    }

    fun clampBitrate(bps: Int, hevc: Boolean): Int {
        val range = encoder(hevc)?.caps?.bitrateRange ?: return bps
        return bps.coerceIn(range.lower, range.upper)
    }

    private fun fallbackSize(option: Int, landscape: Boolean): Size? {
        // No usable MediaCodecList entry: trust CamcorderProfile for 720p/480p only.
        val target = if (option == 0) min(shortSide, 720) else option
        if (target > 720 || target > shortSide) return null
        val ok = try {
            CamcorderProfile.hasProfile(if (target >= 720) CamcorderProfile.QUALITY_720P else CamcorderProfile.QUALITY_480P)
        } catch (e: RuntimeException) {
            false
        }
        if (!ok) return null
        val scale = target.toDouble() / shortSide
        val s = align((shortSide * scale).roundToInt(), 16)
        val l = align((longSide * scale).roundToInt(), 16)
        return if (landscape) Size(l, s) else Size(s, l)
    }

    data class Size(val width: Int, val height: Int) {
        override fun toString(): String = "${width}x$height"
    }

    companion object {
        @Volatile
        private var cached: Capabilities? = null

        /** Blocking. Call from a background thread. */
        fun get(context: Context): Capabilities {
            cached?.let { return it }
            val built = build(context)
            cached = built
            return built
        }

        fun peek(): Capabilities? = cached

        private fun build(context: Context): Capabilities {
            val d = Compat.displaySize(context.applicationContext)
            val shortSide = min(d.x, d.y)
            val longSide = max(d.x, d.y)
            return Capabilities(
                shortSide, longSide,
                findEncoder(MediaFormat.MIMETYPE_VIDEO_AVC),
                if (Compat.canHevc()) findEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC) else null
            )
        }

        private fun findEncoder(mime: String): Encoder? = try {
            val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            // Prefer a hardware encoder; fall back to software only if nothing else exists.
            val chosen = all.firstOrNull { Compat.isHardwareCodec(it) } ?: all.firstOrNull()
            val vc: MediaCodecInfo.VideoCapabilities? = chosen?.getCapabilitiesForType(mime)?.videoCapabilities
            if (chosen != null && vc != null) Encoder(chosen.name, vc) else null
        } catch (e: RuntimeException) {
            null
        }

        private fun align(v: Int, a: Int): Int {
            val al = if (a <= 0) 2 else max(a, 2)
            return v / al * al
        }
    }
}
