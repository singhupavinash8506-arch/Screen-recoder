package com.master.screenrecorder.storage

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.master.screenrecorder.Compat
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Lossless trim with MediaExtractor + MediaMuxer: samples are copied, never re-encoded.
 * The cut starts at the key frame at or before the chosen start (a lossless cut cannot start
 * between key frames). The original file is never modified; a new file is written.
 */
object Trimmer {

    private const val KEY_ROTATION = "rotation-degrees"

    /** Background thread. @return true when the new file was saved. */
    fun trim(ctx: Context, item: MediaItem, startMs: Long, endMs: Long, onProgress: (Int) -> Unit): Boolean {
        if (!item.isVideo || endMs <= startMs) return false
        val ex = MediaExtractor()
        var muxer: MediaMuxer? = null
        var target: Storage.OutputTarget? = null
        var ok = false
        try {
            if (item.uri != null) ex.setDataSource(ctx, item.uri, null) else ex.setDataSource(item.file?.path ?: return false)
            val base = item.name.removeSuffix(".mp4")
            target = Storage.createVideo(ctx, (Storage.sanitizeName(base + "_trim", ".mp4") ?: Storage.newVideoName()))
            val m = if (Compat.canMuxToFd()) {
                Compat.newMuxer(target.fd())
            } else {
                MediaMuxer(target.legacyPath ?: throw IOException("no path"), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            }
            muxer = m

            val map = IntArray(ex.trackCount) { -1 }
            var maxInput = 1024 * 1024
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                ex.selectTrack(i)
                map[i] = m.addTrack(f)
                if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxInput = maxOf(maxInput, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                if (mime.startsWith("video/") && f.containsKey(KEY_ROTATION)) m.setOrientationHint(f.getInteger(KEY_ROTATION))
            }
            if (map.none { it >= 0 }) return false
            m.start()

            val startUs = startMs * 1000L
            val endUs = endMs * 1000L
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val buf = ByteBuffer.allocateDirect(maxOf(maxInput, 4 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()
            var firstUs = -1L
            var wrote = 0
            var lastPct = -1
            while (true) {
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                val t = ex.sampleTime
                if (t > endUs) break
                val track = map.getOrElse(ex.sampleTrackIndex) { -1 }
                if (track >= 0) {
                    if (firstUs < 0) firstUs = t
                    val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, size, (t - firstUs).coerceAtLeast(0), flags)
                    m.writeSampleData(track, buf, info)
                    wrote++
                }
                val pct = (((t - startUs).coerceAtLeast(0)) * 100 / (endUs - startUs).coerceAtLeast(1)).toInt().coerceIn(0, 100)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
                if (!ex.advance()) break
            }
            m.stop()
            ok = wrote > 0
        } catch (e: Exception) {
            ok = false
        } finally {
            try { muxer?.release() } catch (_: RuntimeException) {}
            try { ex.release() } catch (_: RuntimeException) {}
            val t = target
            if (t != null) {
                if (ok) ok = t.commit() else t.discard()
            }
        }
        return ok
    }
}
