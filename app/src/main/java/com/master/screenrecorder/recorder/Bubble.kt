package com.master.screenrecorder.recorder

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import kotlin.math.abs

/**
 * Optional floating controls (needs "Display over other apps", off by default).
 *
 * - Exists only while a recording runs, so it can never cover the system consent dialog.
 * - Touches are ignored when another window covers it (tapjacking).
 * - With "hide from recording" on, the window uses FLAG_SECURE. Android then leaves it out of
 *   the captured frames: it shows as a small black area in the video instead of the controls.
 *   There is no public API to make an overlay fully invisible to MediaProjection.
 * Main thread only.
 */
@SuppressLint("ClickableViewAccessibility") // taps go through performClick(); TalkBack uses the click listener
class Bubble(context: Context, secure: Boolean, private val cb: Callbacks) {

    interface Callbacks {
        fun onTogglePause()
        fun onStop()
        fun onScreenshot()
    }

    private val ctx: Context = ContextThemeWrapper(Compat.overlayContext(context), R.style.Theme_App)
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = ctx.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val animate = Compat.animationsEnabled(ctx)

    private val root = LinearLayout(ctx)
    private val dot = ImageView(ctx)
    private val panel = LinearLayout(ctx)
    private val pauseBtn: ImageButton?
    private var added = false
    private var expanded = false

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        Compat.overlayWindowType(),
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = (160 * density).toInt()
    }

    private val fade = Runnable {
        if (!expanded) root.animate().alpha(0.45f).setDuration(if (animate) 400 else 0).start()
    }

    init {
        root.orientation = LinearLayout.HORIZONTAL
        root.gravity = Gravity.CENTER_VERTICAL
        root.filterTouchesWhenObscured = true

        val dotSize = dp(52)
        dot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
        dot.setBackgroundResource(R.drawable.bg_bubble)
        dot.setImageResource(R.drawable.ic_record)
        dot.setColorFilter(0xFFFFFFFF.toInt())
        dot.setPadding(dp(16), dp(16), dp(16), dp(16))
        dot.contentDescription = ctx.getString(R.string.bubble_desc)
        dot.isFocusable = true
        dot.isClickable = true
        dot.filterTouchesWhenObscured = true
        dot.setOnClickListener { toggle() } // also reached by TalkBack double-tap
        dot.setOnTouchListener(DragListener())
        root.addView(dot)

        panel.orientation = LinearLayout.HORIZONTAL
        panel.setBackgroundResource(R.drawable.bg_bubble_panel)
        panel.setPadding(dp(6), dp(2), dp(6), dp(2))
        panel.visibility = View.GONE
        panel.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) }
        pauseBtn = if (Compat.canPause()) button(R.drawable.ic_pause, R.string.action_pause) { cb.onTogglePause() } else null
        button(R.drawable.ic_stop, R.string.action_stop) { cb.onStop() }
        button(R.drawable.ic_screenshot, R.string.action_screenshot) {
            collapse()
            cb.onScreenshot()
        }
        root.addView(panel)
    }

    private fun button(icon: Int, label: Int, onClick: () -> Unit): ImageButton {
        val b = ImageButton(ctx)
        b.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        b.setBackgroundResource(R.drawable.bg_icon_button)
        b.setImageResource(icon)
        b.setColorFilter(0xFFFFFFFF.toInt())
        b.contentDescription = ctx.getString(label)
        b.filterTouchesWhenObscured = true
        b.setOnClickListener {
            touched()
            onClick()
        }
        panel.addView(b)
        return b
    }

    /** @return false when the overlay permission is missing or the window could not be added. */
    fun show(): Boolean {
        if (added) return true
        if (!Compat.canDrawOverlays(ctx)) return false
        return try {
            wm.addView(root, params)
            added = true
            touched()
            true
        } catch (e: RuntimeException) {
            false
        }
    }

    fun remove() {
        main.removeCallbacks(fade)
        if (!added) return
        added = false
        try {
            wm.removeViewImmediate(root)
        } catch (e: RuntimeException) {
            // already gone
        }
    }

    fun setPaused(paused: Boolean) {
        pauseBtn?.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        pauseBtn?.contentDescription = ctx.getString(if (paused) R.string.action_resume else R.string.action_pause)
    }

    /** Hides the bubble for a screenshot so it is not in the picture. */
    fun setHiddenForCapture(hidden: Boolean) {
        root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    private fun toggle() = if (expanded) collapse() else expand()

    private fun expand() {
        expanded = true
        panel.visibility = View.VISIBLE
        touched()
    }

    private fun collapse() {
        expanded = false
        panel.visibility = View.GONE
        touched()
    }

    private fun touched() {
        main.removeCallbacks(fade)
        root.animate().cancel()
        root.alpha = 1f
        main.postDelayed(fade, 3_000L)
    }

    private fun snapToEdge() {
        val screenW = Compat.displaySize(ctx).x
        val w = root.width
        val target = if (params.x + w / 2 < screenW / 2) 0 else screenW - w
        if (!animate) {
            params.x = target
            update()
            return
        }
        ValueAnimator.ofInt(params.x, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                params.x = it.animatedValue as Int
                update()
            }
            start()
        }
    }

    private fun update() {
        if (!added) return
        try {
            wm.updateViewLayout(root, params)
        } catch (e: RuntimeException) {
            // removed meanwhile
        }
    }

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    private inner class DragListener : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        @SuppressLint("ClickableViewAccessibility") // performClick() is called on tap
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    touched()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = (startY + dy.toInt()).coerceAtLeast(0)
                        update()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) snapToEdge() else v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> if (dragging) snapToEdge()
            }
            return true
        }
    }
}
