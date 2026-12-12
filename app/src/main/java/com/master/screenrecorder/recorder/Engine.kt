package com.master.screenrecorder.recorder

import android.view.Surface

/** One recording pipeline. Created, used and released on the service worker thread. */
interface Engine {
    /** Surface the VirtualDisplay renders into. Valid after construction. */
    val inputSurface: Surface

    /** True when HEVC was requested but the encoder fell back to H.264. */
    val fellBackToH264: Boolean

    fun start()

    /** @return false when pause is not supported on this Android version. */
    fun pause(): Boolean

    fun resume(): Boolean

    /**
     * Finishes the file. Never throws.
     * @return true when the output is a valid, playable file.
     */
    fun stop(): Boolean

    /** Frees every native resource. Safe to call more than once. Never throws. */
    fun release()
}
