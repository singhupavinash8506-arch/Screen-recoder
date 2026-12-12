package com.master.screenrecorder.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import kotlin.math.min

/**
 * The big Record button. A circle that morphs into a rounded square while recording.
 * The morph is skipped when the user turned system animations off.
 *
 * Tapjacking defence: filterTouchesWhenObscured is always on, so a touch that lands under another
 * app's window is dropped and the user is told why.
 */
class RecordButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var progress = 0f // 0 = circle (idle), 1 = square (recording)
    private var pulse = 0f
    private var animator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    var recording = false
        private set

    /** Called when a start tap was blocked because another window covers ours. */
    var onObscuredTouch: (() -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        filterTouchesWhenObscured = true
        ring.color = Ui.attrColor(context, R.attr.appOutline)
        fill.color = Ui.attrColor(context, R.attr.appRecord)
        glow.color = Ui.attrColor(context, R.attr.appRecord)
    }

    fun setRecording(on: Boolean, animate: Boolean = true) {
        if (on == recording) return
        recording = on
        animator?.cancel()
        val end = if (on) 1f else 0f
        if (!animate || !Compat.animationsEnabled(context)) {
            progress = end
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(progress, end).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Draws attention to the button (used by the "Record" launcher shortcut). */
    fun highlight() {
        if (!Compat.animationsEnabled(context)) return
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            repeatCount = 2
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean {
        // filterTouchesWhenObscured drops touches when another app's window covers this point.
        val allowed = super.onFilterTouchEventForSecurity(event)
        if (!allowed && event.actionMasked == MotionEvent.ACTION_UP) onObscuredTouch?.invoke()
        return allowed
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f
        val stroke = r * 0.06f
        ring.strokeWidth = stroke

        if (pulse > 0f && pulse < 1f) {
            glow.alpha = ((1f - pulse) * 90).toInt()
            canvas.drawCircle(cx, cy, r * (0.85f + 0.15f * pulse), glow)
        }
        canvas.drawCircle(cx, cy, r - stroke, ring)

        // Inner shape: circle of radius 0.72r -> rounded square of half-size 0.38r.
        val half = lerp(r * 0.72f, r * 0.38f, progress)
        val corner = lerp(half, r * 0.12f, progress)
        rect.set(cx - half, cy - half, cx + half, cy + half)
        fill.alpha = if (isEnabled) 255 else 110
        canvas.drawRoundRect(rect, corner, corner, fill)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        pulseAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
