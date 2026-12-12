package com.master.screenrecorder.ui

import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R

/** First run: what it does, which permissions and why, the privacy promise. */
class OnboardingActivity : BaseActivity() {

    private class Page(val icon: Int, val title: Int, val body: Int)

    private val pages = listOf(
        Page(R.drawable.ic_record, R.string.ob1_title, R.string.ob1_body),
        Page(R.drawable.ic_shield, R.string.ob2_title, R.string.ob2_body),
        Page(R.drawable.ic_cloud_off, R.string.ob3_title, R.string.ob3_body)
    )

    private var index = 0
    private lateinit var pageView: View
    private lateinit var icon: ImageView
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var dots: LinearLayout
    private lateinit var back: TextView
    private lateinit var next: TextView
    private var backToken: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)
        Compat.applySystemBarPadding(findViewById(R.id.root))
        pageView = findViewById(R.id.page)
        icon = findViewById(R.id.icon)
        title = findViewById(R.id.title)
        body = findViewById(R.id.body)
        dots = findViewById(R.id.dots)
        back = findViewById(R.id.btn_back)
        next = findViewById(R.id.btn_next)
        Ui.tint(icon, R.attr.appOnPrimaryContainer)

        for (i in pages.indices) {
            val d = View(this)
            val lp = LinearLayout.LayoutParams(Ui.dp(this, 8), Ui.dp(this, 8))
            lp.marginStart = Ui.dp(this, 4)
            lp.marginEnd = Ui.dp(this, 4)
            dots.addView(d, lp)
        }
        index = savedInstanceState?.getInt("i", 0)?.coerceIn(0, pages.lastIndex) ?: 0
        next.setOnClickListener { if (index < pages.lastIndex) go(index + 1) else done() }
        back.setOnClickListener { if (index == 0) done() else go(index - 1) }
        backToken = Compat.registerBack(this) { onBackKey() }
        show(animate = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("i", index)
    }

    override fun onDestroy() {
        Compat.unregisterBack(this, backToken)
        super.onDestroy()
    }

    // Android 5-12 only. Android 13+ (predictive back) uses the OnBackInvokedCallback from Compat.registerBack.
    @Deprecated("Used only below Android 13; newer versions use OnBackInvokedCallback")
    @android.annotation.SuppressLint("GestureBackNavigation")
    override fun onBackPressed() = onBackKey()

    private fun onBackKey() {
        if (index > 0) go(index - 1) else done()
    }

    private fun go(i: Int) {
        val forward = i > index
        index = i
        if (!Compat.animationsEnabled(this)) {
            show(false)
            return
        }
        val dx = Ui.dp(this, 32).toFloat() * if (forward) -1 else 1
        pageView.animate().alpha(0f).translationX(dx).setDuration(140).withEndAction {
            show(false)
            pageView.translationX = -dx
            pageView.animate().alpha(1f).translationX(0f).setDuration(200).start()
        }.start()
    }

    private fun show(animate: Boolean) {
        val p = pages[index]
        icon.setImageResource(p.icon)
        title.setText(p.title)
        body.setText(p.body)
        back.setText(if (index == 0) R.string.skip else R.string.back)
        next.setText(if (index == pages.lastIndex) R.string.get_started else R.string.next)
        for (i in 0 until dots.childCount) {
            val d = dots.getChildAt(i)
            d.setBackgroundResource(if (i == index) R.drawable.bg_dot_on else R.drawable.bg_dot)
            d.layoutParams = d.layoutParams.apply { width = Ui.dp(this@OnboardingActivity, if (i == index) 24 else 8) }
        }
        if (!animate) pageView.alpha = 1f
    }

    private fun done() {
        settings.onboarded = true
        finish()
    }
}
