package com.master.screenrecorder.recorder

import android.content.Context
import android.media.MediaRecorder
import android.view.Surface
import com.master.screenrecorder.Compat
import com.master.screenrecorder.settings.AppSettings
import java.io.FileDescriptor
import java.io.IOException

/**
 * Default pipeline: MediaRecorder with a Surface video source (hardware encoder), plus the
 * microphone when the user turned it on. Phone-call audio sources are never used.
 *
 * Must be created on a thread with a Looper (the service worker) so that error and info
 * callbacks arrive there.
 */
class MediaRecorderEngine(
    ctx: Context,
    private val cfg: RecordingConfig,
    private val fd: FileDescriptor,
    private val onError: () -> Unit,
    private val onLimitReached: () -> Unit
) : Engine {

    private val recorder: MediaRecorder = Compat.newMediaRecorder(ctx)
    private var released = false
    override var fellBackToH264: Boolean = false
        private set

    init {
        try {
            configure(cfg.hevc)
        } catch (e: Exception) {
            if (!cfg.hevc) {
                release()
                throw IOException("MediaRecorder prepare failed", e)
            }
            // HEVC accepted by MediaCodecList but refused here: fall back to H.264 once.
            try {
                recorder.reset()
                configure(false)
                fellBackToH264 = true
            } catch (e2: Exception) {
                release()
                throw IOException("MediaRecorder prepare failed", e2)
            }
        }
    }

    private fun configure(hevc: Boolean) {
        val mic = cfg.audio == AppSettings.AUDIO_MIC
        if (mic) recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setOutputFile(fd)
        recorder.setVideoEncoder(Compat.recorderVideoEncoder(hevc))
        if (mic) {
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(RecordingConfig.AUDIO_BITRATE)
            recorder.setAudioSamplingRate(44_100)
            recorder.setAudioChannels(1)
        }
        recorder.setVideoSize(cfg.width, cfg.height)
        recorder.setVideoFrameRate(cfg.fps)
        recorder.setVideoEncodingBitRate(cfg.bitrate)
        recorder.setMaxFileSize(cfg.maxFileBytes)
        recorder.setOnErrorListener { _, _, _ -> onError() }
        recorder.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
            ) {
                onLimitReached()
            }
        }
        recorder.prepare()
    }

    override val inputSurface: Surface get() = recorder.surface

    override fun start() = recorder.start()

    override fun pause(): Boolean = try {
        Compat.pauseRecorder(recorder)
    } catch (e: IllegalStateException) {
        false
    }

    override fun resume(): Boolean = try {
        Compat.resumeRecorder(recorder)
    } catch (e: IllegalStateException) {
        false
    }

    override fun stop(): Boolean = try {
        // Throws RuntimeException when no valid frame was written (e.g. stop right after start).
        recorder.stop()
        true
    } catch (e: RuntimeException) {
        false
    }

    override fun release() {
        if (released) return
        released = true
        try {
            recorder.reset()
        } catch (e: RuntimeException) {
            // ignore: already in an error state
        }
        try {
            recorder.release()
        } catch (e: RuntimeException) {
            // ignore
        }
    }
}
