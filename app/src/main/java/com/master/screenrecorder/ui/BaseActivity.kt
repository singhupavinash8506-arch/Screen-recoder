package com.master.screenrecorder.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.settings.AppSettings

/**
 * Plain framework Activity (no AndroidX). Applies the chosen theme (system/light/dark,
 * Material You on 12+, optional true black), edge-to-edge layout, and FLAG_SECURE where needed.
 */
abstract class BaseActivity : Activity() {

    protected lateinit var settings: AppSettings
    private var themeKey = ""

    /** Screens that show recordings return true when "Lock library" is on. */
    protected open val secureWindow: Boolean get() = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val mode = AppSettings(newBase).theme
        if (mode != AppSettings.THEME_SYSTEM) {
            val c = Configuration()
            val night = if (mode == AppSettings.THEME_DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            c.uiMode = (newBase.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            applyOverrideConfiguration(c)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        settings = AppSettings(this)
        themeKey = currentThemeKey()
        val dynamic = settings.dynamicColor && Compat.canDynamicColor()
        setTheme(if (dynamic) R.style.Theme_App_Dynamic else R.style.Theme_App)
        if (settings.trueBlack && isNight()) theme.applyStyle(R.style.ThemeOverlay_App_Black, true)
        super.onCreate(savedInstanceState)
        Compat.edgeToEdge(window, lightBars = !isNight())
    }

    override fun onResume() {
        super.onResume()
        // Theme settings changed on another screen: rebuild with the new look.
        if (themeKey != currentThemeKey()) {
            recreate()
            return
        }
        Compat.setSecure(this, secureWindow)
    }

    private fun currentThemeKey(): String =
        settings.theme + settings.dynamicColor + settings.trueBlack

    protected fun isNight(): Boolean =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Wires the shared top bar (layout/view_toolbar). */
    protected fun setupToolbar(title: CharSequence, back: Boolean = true) {
        findViewById<TextView>(R.id.toolbar_title)?.text = title
        val b = findViewById<ImageButton>(R.id.toolbar_back) ?: return
        if (back) {
            b.visibility = View.VISIBLE
            b.setOnClickListener { finish() }
        } else {
            b.visibility = View.GONE
        }
    }
}
