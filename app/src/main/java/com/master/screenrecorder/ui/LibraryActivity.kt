package com.master.screenrecorder.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.storage.MediaItem
import com.master.screenrecorder.storage.Storage

/** Recordings and screenshots made by this app. Long-press to multi-select. */
class LibraryActivity : BaseActivity() {

    override val secureWindow: Boolean get() = settings.libraryLock

    private lateinit var grid: GridView
    private lateinit var empty: TextView
    private lateinit var actions: LinearLayout
    private val items = ArrayList<MediaItem>()
    private val selected = LinkedHashSet<String>()
    private val adapter = Adapter()
    private var backToken: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)
        Compat.applySystemBarPadding(findViewById(R.id.root), bottom = false)
        Compat.applySystemBarPadding(findViewById(R.id.grid), top = false)
        Ui.tint(findViewById(R.id.toolbar_back), R.attr.appOnSurface)
        grid = findViewById(R.id.grid)
        empty = findViewById(R.id.empty)
        actions = findViewById(R.id.toolbar_actions)
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            val item = items.getOrNull(pos) ?: return@setOnItemClickListener
            if (selected.isNotEmpty()) toggle(item) else open(item)
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            items.getOrNull(pos)?.let { toggle(it) }
            true
        }
        backToken = Compat.registerBack(this) { onBackKey() }
        renderToolbar()
    }

    override fun onStart() {
        super.onStart()
        reload()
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
        if (selected.isNotEmpty()) {
            selected.clear()
            renderToolbar()
            adapter.notifyDataSetChanged()
        } else {
            finish()
        }
    }

    private fun reload() {
        val app = applicationContext
        Ui.bg({ Storage.list(app) }) { list ->
            if (isFinishing || isDestroyed) return@bg
            items.clear()
            items.addAll(list ?: emptyList())
            selected.retainAll(items.map { it.key }.toSet())
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            adapter.notifyDataSetChanged()
            renderToolbar()
            // MediaStore fills DURATION after scanning; look up missing ones in the background.
            for (item in items.filter { it.isVideo && it.durationMs <= 0 }) {
                Ui.bg({ Storage.durationOf(app, item) }) { d ->
                    val i = items.indexOfFirst { it.key == item.key }
                    if (i >= 0 && (d ?: 0) > 0) {
                        items[i] = items[i].copy(durationMs = d ?: 0)
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }
    }

    private fun toggle(item: MediaItem) {
        if (!selected.remove(item.key)) selected.add(item.key)
        renderToolbar()
        adapter.notifyDataSetChanged()
    }

    private fun selectedItems() = items.filter { it.key in selected }

    private fun renderToolbar() {
        actions.removeAllViews()
        if (selected.isEmpty()) {
            setupToolbar(getString(R.string.library))
            return
        }
        setupToolbar(resources.getQuantityString(R.plurals.selected_count, selected.size, selected.size))
        findViewById<ImageButton>(R.id.toolbar_back).setOnClickListener { onBackKey() }
        if (Compat.usesMediaStore()) {
            addAction(R.drawable.ic_share, R.string.share) { MediaActions.share(this, selectedItems()) }
        }
        addAction(R.drawable.ic_delete, R.string.delete) {
            MediaActions.delete(this, selectedItems()) {
                selected.clear()
                reload()
            }
        }
    }

    private fun addAction(icon: Int, label: Int, onClick: () -> Unit) {
        val b = ImageButton(this, null, 0, R.style.Widget_App_IconButton)
        b.layoutParams = LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48))
        b.setImageResource(icon)
        Ui.tint(b, R.attr.appOnSurface)
        b.contentDescription = getString(label)
        b.setOnClickListener { onClick() }
        actions.addView(b)
    }

    private fun open(item: MediaItem) {
        startActivity(Storage.putItem(Intent(this, PlayerActivity::class.java), item))
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].key.hashCode().toLong()
        override fun hasStableIds() = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_media, parent, false).also {
                it.findViewById<View>(R.id.frame).clipToOutline = true
            }
            val item = items[position]
            val thumb = v.findViewById<ImageView>(R.id.thumb)
            val duration = v.findViewById<TextView>(R.id.duration)
            val check = v.findViewById<ImageView>(R.id.check)
            v.findViewById<TextView>(R.id.name).text = item.name
            v.findViewById<TextView>(R.id.meta).text = getString(
                R.string.item_meta, Ui.size(this@LibraryActivity, item.sizeBytes), Ui.date(item.dateMs)
            )
            if (item.isVideo && item.durationMs > 0) {
                duration.visibility = View.VISIBLE
                duration.text = Ui.duration(item.durationMs)
            } else if (!item.isVideo) {
                duration.visibility = View.VISIBLE
                duration.setText(R.string.label_image)
            } else {
                duration.visibility = View.GONE
            }
            val isSel = item.key in selected
            check.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
            check.setImageResource(if (isSel) R.drawable.ic_check_circle else R.drawable.ic_circle_outline)
            check.setColorFilter(if (isSel) Ui.attrColor(this@LibraryActivity, R.attr.appPrimary) else 0xFFFFFFFF.toInt())
            thumb.alpha = if (isSel) 0.6f else 1f
            v.contentDescription = getString(
                if (item.isVideo) R.string.cd_open_video else R.string.cd_open_image, item.name
            ) + if (isSel) ", " + getString(R.string.state_selected) else ""
            Ui.loadThumb(thumb, item)
            return v
        }
    }
}
