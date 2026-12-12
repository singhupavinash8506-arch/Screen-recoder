package com.master.screenrecorder.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R

/**
 * Gentle help for phones that kill background services (Xiaomi, Oppo, Vivo, Realme, Samsung,
 * Huawei...). Only opens system settings screens; never asks for exact-alarm, battery-exemption
 * or all-files permissions.
 */
class HelpActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        Compat.applySystemBarPadding(findViewById(R.id.root))
        Ui.tint(findViewById(R.id.toolbar_back), R.attr.appOnSurface)
        setupToolbar(getString(R.string.help_title))
        val list = findViewById<LinearLayout>(R.id.list)
        val pad = Ui.dp(this, 24)

        fun text(res: Int, style: Int) {
            val tv = TextView(this, null, 0, style)
            tv.setText(res)
            tv.setPadding(pad, Ui.dp(this, 12), pad, 0)
            tv.setLineSpacing(0f, 1.2f)
            list.addView(tv)
        }

        fun button(res: Int, onClick: () -> Unit) {
            val b = TextView(this, null, 0, R.style.Widget_App_Button_Tonal)
            b.setText(res)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.setMargins(pad, Ui.dp(this, 16), pad, 0)
            b.setOnClickListener { onClick() }
            list.addView(b, lp)
        }

        text(R.string.help_intro, R.style.Text_Body)
        text(R.string.help_steps_title, R.style.Text_TitleSmall)
        text(R.string.help_steps, R.style.Text_BodySmall)
        text(R.string.help_brands_title, R.style.Text_TitleSmall)
        text(R.string.help_brands, R.style.Text_BodySmall)
        button(R.string.help_open_app_settings) {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        if (Compat.hasRuntimePermissions()) {
            button(R.string.help_open_battery) { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        text(R.string.help_errors_title, R.style.Text_TitleSmall)
        text(R.string.help_errors, R.style.Text_BodySmall)
    }

    private fun open(i: Intent) {
        try {
            startActivity(i)
        } catch (e: ActivityNotFoundException) {
            Ui.toast(this, R.string.settings_unavailable)
        }
    }
}
