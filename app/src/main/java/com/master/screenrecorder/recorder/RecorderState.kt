package com.master.screenrecorder.recorder

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Process-local, observable recording state. Written only by [RecorderService] on its worker
 * thread; observers are called on the main thread. Holds no Context, MediaProjection or Intent.
 */
object RecorderState {

    enum class Phase { IDLE, STARTING, RECORDING, STOPPING }

    data class Snapshot(
        val phase: Phase = Phase.IDLE,
        val paused: Boolean = false,
        /** Recorded time before the current running segment. */
        val accumulatedMs: Long = 0L,
        /** elapsedRealtime when the current running segment started, 0 while paused/not recording. */
        val segmentStart: Long = 0L,
        /** elapsedRealtime when the countdown ends (STARTING only). */
        val countdownEnd: Long = 0L,
        val withAudio: Boolean = false,
        /** String resource of a short status note (paused reason, warning), 0 = none. */
        val noteRes: Int = 0,
        /** Monotonic id + string resource of the last one-shot message for the UI. */
        val eventId: Int = 0,
        val eventRes: Int = 0
    ) {
        val active: Boolean get() = phase != Phase.IDLE

        fun elapsedMs(now: Long = SystemClock.elapsedRealtime()): Long =
            accumulatedMs + if (segmentStart > 0L) now - segmentStart else 0L
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()

    @Volatile
    var current: Snapshot = Snapshot()
        private set

    fun set(s: Snapshot) {
        current = s
        main.post { for (l in listeners) l(s) }
    }

    fun update(block: (Snapshot) -> Snapshot) = set(block(current))

    fun event(res: Int) = update { it.copy(eventId = it.eventId + 1, eventRes = res) }

    fun observe(listener: (Snapshot) -> Unit) {
        listeners.addIfAbsent(listener)
        listener(current)
    }

    fun unobserve(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }
}
