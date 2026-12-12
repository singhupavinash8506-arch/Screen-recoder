package com.master.screenrecorder.recorder

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Bundle
import android.view.Surface
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Internal-audio pipeline (Android 10+ only, called after Compat.canInternalAudio()).
 * MediaRecorder cannot take AudioPlaybackCapture input, so this uses
 * MediaCodec (video, Surface input) + AudioRecord (playback capture) + MediaCodec (AAC) + MediaMuxer.
 *
 * Only media/game/unknown playback is captured. Voice-call audio is not capturable by design
 * (USAGE_VOICE_COMMUNICATION is excluded by the platform), and apps can opt out of capture.
 */
@TargetApi(29)
class CodecEngine(
    cfg: RecordingConfig,
    projection: MediaProjection,
    fd: FileDescriptor,
    private val onError: () -> Unit
) : Engine {

    private class Pending(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private val lock = Object()
    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val videoCodec: MediaCodec
    private val audioCodec: MediaCodec
    private val audioRecord: AudioRecord
    override val inputSurface: Surface
    override var fellBackToH264: Boolean = false
        private set

    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var audioDropped = false
    private var videoFormatAtMs = 0L
    private val pending = ArrayList<Pending>()
    private var pendingBytes = 0L
    private var lastPts = longArrayOf(-1L, -1L)
    private var wroteVideo = false

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var failed = false
    private var pauseStartUs = 0L
    @Volatile private var pausedTotalUs = 0L

    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private var released = false

    init {
        var vc: MediaCodec? = null
        var ac: MediaCodec? = null
        var ar: AudioRecord? = null
        var surface: Surface? = null
        try {
            vc = createVideoEncoder(cfg, cfg.hevc) ?: createVideoEncoder(cfg, false)?.also { fellBackToH264 = cfg.hevc }
                ?: throw IOException("no video encoder")
            surface = vc.createInputSurface()

            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, RecordingConfig.AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            ac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            ac.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

            ar = buildAudioRecord(projection)
            if (ar.state != AudioRecord.STATE_INITIALIZED) throw IOException("AudioRecord init failed")
        } catch (e: Exception) {
            try { ar?.release() } catch (_: RuntimeException) {}
            try { ac?.release() } catch (_: RuntimeException) {}
            try { surface?.release() } catch (_: RuntimeException) {}
            try { vc?.release() } catch (_: RuntimeException) {}
            try { muxer.release() } catch (_: RuntimeException) {}
            throw if (e is IOException) e else IOException("codec setup failed", e)
        }
        videoCodec = vc
        audioCodec = ac
        audioRecord = ar
        inputSurface = surface
    }

    private fun createVideoEncoder(cfg: RecordingConfig, hevc: Boolean): MediaCodec? {
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val f = MediaFormat.createVideoFormat(mime, cfg.width, cfg.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, cfg.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, cfg.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // Keep frames flowing on a static screen so the file has a steady timeline.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / cfg.fps)
        }
        var codec: MediaCodec? = null
        return try {
            codec = MediaCodec.createEncoderByType(mime)
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec
        } catch (e: Exception) {
            try { codec?.release() } catch (_: RuntimeException) {}
            null
        }
    }

    // RECORD_AUDIO is checked by RecordingConfig.resolve before this engine is chosen.
    @SuppressLint("MissingPermission")
    private fun buildAudioRecord(projection: MediaProjection): AudioRecord {
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(min * 2, 16 * 1024))
            .setAudioPlaybackCaptureConfig(capture)
            .build()
    }

    override fun start() {
        videoCodec.start()
        audioCodec.start()
        audioRecord.startRecording()
        running = true
        videoThread = Thread({ guarded { videoLoop() } }, "msr-video").also { it.start() }
        audioThread = Thread({ guarded { audioLoop() } }, "msr-audio").also { it.start() }
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (running) {
                failed = true
                onError()
            }
        }
    }

    override fun pause(): Boolean {
        if (!running || paused) return true
        pauseStartUs = nowUs()
        paused = true
        return true
    }

    override fun resume(): Boolean {
        if (!running || !paused) return true
        pausedTotalUs += nowUs() - pauseStartUs
        paused = false
        try {
            videoCodec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (e: IllegalStateException) {
            // encoder will emit a key frame at the next I-frame interval anyway
        }
        return true
    }

    // ---- Video -------------------------------------------------------------------------------

    private fun videoLoop() {
        val info = MediaCodec.BufferInfo()
        var eosAt = 0L
        while (true) {
            if (!running && eosAt == 0L) {
                try { videoCodec.signalEndOfInputStream() } catch (_: IllegalStateException) {}
                eosAt = System.currentTimeMillis()
            }
            if (eosAt > 0L && System.currentTimeMillis() - eosAt > DRAIN_TIMEOUT_MS) return
            val idx = videoCodec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(TRACK_VIDEO, videoCodec.outputFormat)
                idx >= 0 -> {
                    val buf = videoCodec.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && buf != null && !paused) {
                        info.presentationTimeUs -= pausedTotalUs
                        write(TRACK_VIDEO, buf, info)
                    }
                    videoCodec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
            maybeStartWithoutAudio()
        }
    }

    // ---- Audio -------------------------------------------------------------------------------

    private fun audioLoop() {
        val info = MediaCodec.BufferInfo()
        val scratch = ByteArray(8 * 1024)
        var anchorUs = -1L
        var frames = 0L
        var eosQueued = false
        var eosAt = 0L
        while (true) {
            if (!running && !eosQueued) {
                val i = audioCodec.dequeueInputBuffer(TIMEOUT_US)
                if (i >= 0) {
                    val pts = if (anchorUs < 0) 0L else anchorUs + frames * 1_000_000L / SAMPLE_RATE
                    audioCodec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                    eosAt = System.currentTimeMillis()
                }
            } else if (running && paused) {
                audioRecord.read(scratch, 0, scratch.size) // keep the capture buffer drained, discard
            } else if (running) {
                val i = audioCodec.dequeueInputBuffer(TIMEOUT_US)
                if (i >= 0) {
                    val inBuf = audioCodec.getInputBuffer(i)
                    if (inBuf == null) {
                        audioCodec.queueInputBuffer(i, 0, 0, 0, 0)
                    } else {
                        inBuf.clear()
                        val n = audioRecord.read(inBuf, inBuf.capacity())
                        if (anchorUs < 0) anchorUs = nowUs() - pausedTotalUs
                        val pts = anchorUs + frames * 1_000_000L / SAMPLE_RATE
                        if (n > 0) {
                            audioCodec.queueInputBuffer(i, 0, n, pts, 0)
                            frames += n / BYTES_PER_FRAME
                        } else {
                            audioCodec.queueInputBuffer(i, 0, 0, pts, 0)
                            if (n < 0) throw IOException("AudioRecord read error")
                        }
                    }
                }
            }
            if (eosQueued && System.currentTimeMillis() - eosAt > DRAIN_TIMEOUT_MS) return
            if (drainAudio(info)) return
        }
    }

    /** @return true at end of stream. */
    private fun drainAudio(info: MediaCodec.BufferInfo): Boolean {
        while (true) {
            val idx = audioCodec.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(TRACK_AUDIO, audioCodec.outputFormat)
                idx >= 0 -> {
                    val buf = audioCodec.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && buf != null) write(TRACK_AUDIO, buf, info)
                    audioCodec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
                else -> return false
            }
        }
    }

    // ---- Muxer -------------------------------------------------------------------------------

    private fun addTrack(kind: Int, format: MediaFormat) = synchronized(lock) {
        if (muxerStarted) return@synchronized
        if (kind == TRACK_VIDEO && videoTrack < 0) {
            videoTrack = muxer.addTrack(format)
            videoFormatAtMs = System.currentTimeMillis()
        }
        if (kind == TRACK_AUDIO && audioTrack < 0) audioTrack = muxer.addTrack(format)
        if (videoTrack >= 0 && audioTrack >= 0) startMuxerLocked()
    }

    /** If the audio encoder never produces a format (capture blocked), record video only. */
    private fun maybeStartWithoutAudio() = synchronized(lock) {
        if (!muxerStarted && videoTrack >= 0 && audioTrack < 0 &&
            System.currentTimeMillis() - videoFormatAtMs > AUDIO_WAIT_MS
        ) {
            audioDropped = true
            startMuxerLocked()
        }
    }

    private fun startMuxerLocked() {
        muxer.start()
        muxerStarted = true
        for (p in pending) writeLocked(p.track, p.data, p.info)
        pending.clear()
        pendingBytes = 0
    }

    private fun write(kind: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(lock) {
        if (!muxerStarted) {
            if (pendingBytes + info.size > MAX_PENDING_BYTES) return@synchronized
            buf.position(info.offset)
            buf.limit(info.offset + info.size)
            val copy = ByteBuffer.allocateDirect(info.size)
            copy.put(buf)
            copy.flip()
            val ci = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
            pending.add(Pending(kind, copy, ci))
            pendingBytes += info.size
            return@synchronized
        }
        writeLocked(kind, buf, info)
    }

    private fun writeLocked(kind: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
        val track = if (kind == TRACK_VIDEO) videoTrack else audioTrack
        if (track < 0 || (kind == TRACK_AUDIO && audioDropped)) return
        // MediaMuxer needs strictly increasing timestamps per track.
        if (info.presentationTimeUs <= lastPts[kind]) info.presentationTimeUs = lastPts[kind] + 1
        lastPts[kind] = info.presentationTimeUs
        muxer.writeSampleData(track, buf, info)
        if (kind == TRACK_VIDEO) wroteVideo = true
    }

    // ---- Stop / release ------------------------------------------------------------------------

    override fun stop(): Boolean {
        if (!running) return false
        running = false
        try { audioRecord.stop() } catch (_: IllegalStateException) {}
        joinQuietly(videoThread)
        joinQuietly(audioThread)
        return synchronized(lock) {
            if (!muxerStarted || !wroteVideo) {
                false
            } else {
                try {
                    muxer.stop()
                    !failed
                } catch (e: RuntimeException) {
                    false
                }
            }
        }
    }

    private fun joinQuietly(t: Thread?) {
        try {
            t?.join(DRAIN_TIMEOUT_MS + 1_000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun release() {
        if (released) return
        released = true
        running = false
        joinQuietly(videoThread)
        joinQuietly(audioThread)
        try { audioRecord.release() } catch (_: RuntimeException) {}
        try { videoCodec.stop() } catch (_: RuntimeException) {}
        try { videoCodec.release() } catch (_: RuntimeException) {}
        try { audioCodec.stop() } catch (_: RuntimeException) {}
        try { audioCodec.release() } catch (_: RuntimeException) {}
        try { inputSurface.release() } catch (_: RuntimeException) {}
        try { muxer.release() } catch (_: RuntimeException) {}
    }

    private fun nowUs(): Long = System.nanoTime() / 1000L

    private companion object {
        const val TRACK_VIDEO = 0
        const val TRACK_AUDIO = 1
        const val SAMPLE_RATE = 44_100
        const val CHANNELS = 2
        const val BYTES_PER_FRAME = 4 // 16-bit stereo
        const val TIMEOUT_US = 10_000L
        const val DRAIN_TIMEOUT_MS = 2_000L
        const val AUDIO_WAIT_MS = 2_500L
        const val MAX_PENDING_BYTES = 32L * 1024 * 1024
    }
}
