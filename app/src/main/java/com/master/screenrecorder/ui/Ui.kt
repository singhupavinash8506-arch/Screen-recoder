package com.master.screenrecorder.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.TypedValue
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.settings.AppSettings
import com.master.screenrecorder.storage.MediaItem
import com.master.screenrecorder.storage.Storage
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** Small UI helpers shared by all screens. */
object Ui {

    val main = Handler(Looper.getMainLooper())

    private val threadCount = AtomicInteger()

    /** Background work (listing, thumbnails, trimming). Never block the main thread. */
    val io: ExecutorService = Executors.newFixedThreadPool(2, ThreadFactory { r ->
        Thread(r, "msr-io-" + threadCount.incrementAndGet()).apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    })

    fun bg(work: () -> Unit) {
        io.execute {
            try {
                work()
            } catch (e: Exception) {
                // A failed background task must never crash the app; the UI shows its own error.
            }
        }
    }

    /** Runs [work] in the background, then [done] on the main thread (null if [work] threw). */
    fun <T> bg(work: () -> T?, done: (T?) -> Unit) {
        io.execute {
            val r = try {
                work()
            } catch (e: Exception) {
                null
            }
            main.post { done(r) }
        }
    }

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun attrColor(ctx: Context, attr: Int): Int {
        val tv = TypedValue()
        ctx.theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) Compat.color(ctx, tv.resourceId) else tv.data
    }

    fun tinted(ctx: Context, res: Int, color: Int): Drawable? =
        ctx.getDrawable(res)?.mutate()?.apply { setTint(color) }

    /** Start icon on a TextView, tinted (android:drawableTint needs API 23). */
    fun setStartIcon(tv: TextView, res: Int, colorAttr: Int = R.attr.appOnSurface) {
        val d = if (res == 0) null else tinted(tv.context, res, attrColor(tv.context, colorAttr))
        val size = dp(tv.context, 18)
        d?.setBounds(0, 0, size, size)
        tv.setCompoundDrawablesRelative(d, null, null, null)
    }

    fun tint(iv: ImageView, colorAttr: Int) {
        iv.setColorFilter(attrColor(iv.context, colorAttr))
    }

    fun toast(ctx: Context, res: Int) = Toast.makeText(ctx, res, Toast.LENGTH_SHORT).show()
    fun toast(ctx: Context, text: CharSequence) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()

    fun dialog(ctx: Context): AlertDialog.Builder {
        val dynamic = AppSettings(ctx).dynamicColor && Compat.canDynamicColor()
        return AlertDialog.Builder(ctx, if (dynamic) R.style.Theme_App_Dialog_Dynamic else R.style.Theme_App_Dialog)
    }

    /** Single-choice dialog over an allow-list. */
    fun <T> choose(
        ctx: Context,
        title: Int,
        options: List<T>,
        current: T,
        label: (T) -> String,
        onPick: (T) -> Unit
    ) {
        if (options.isEmpty()) return
        val labels = options.map(label).toTypedArray()
        val checked = options.indexOf(current)
        dialog(ctx).setTitle(title)
            .setSingleChoiceItems(labels, checked) { d, which ->
                d.dismiss()
                onPick(options[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- Formatting ------------------------------------------------------------------------

    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun size(ctx: Context, bytes: Long): String = android.text.format.Formatter.formatShortFileSize(ctx, bytes)

    fun date(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

    fun minutesLeft(ctx: Context, minutes: Long): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) ctx.getString(R.string.time_h_m, h, m) else ctx.getString(R.string.time_m, m)
    }

    fun resolutionLabel(ctx: Context, opt: Int): String =
        if (opt == 0) ctx.getString(R.string.res_auto) else ctx.getString(R.string.res_p, opt)

    fun audioLabel(ctx: Context, a: String): String = ctx.getString(
        when (a) {
            AppSettings.AUDIO_MIC -> R.string.audio_mic
            AppSettings.AUDIO_INTERNAL -> R.string.audio_internal
            else -> R.string.audio_none
        }
    )

    fun countdownLabel(ctx: Context, s: Int): String =
        if (s == 0) ctx.getString(R.string.off) else ctx.getString(R.string.seconds_short, s)

    // ---- Thumbnails --------------------------------------------------------------------------

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun clearThumb(key: String) {
        cache.remove(key)
    }

    /** Loads a thumbnail off the main thread; ignores results for recycled views. */
    fun loadThumb(iv: ImageView, item: MediaItem) {
        val key = item.key + ":" + item.name
        iv.tag = key
        val hit = cache.get(key)
        if (hit != null) {
            iv.setImageBitmap(hit)
            return
        }
        iv.setImageDrawable(null)
        val ctx = iv.context.applicationContext
        bg({ Storage.thumbnail(ctx, item, 320, 320) }) { bmp ->
            if (bmp != null) cache.put(key, bmp)
            if (iv.tag == key) iv.setImageBitmap(bmp)
        }
    }
}
