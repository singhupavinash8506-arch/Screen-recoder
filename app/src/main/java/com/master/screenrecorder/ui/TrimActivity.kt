package com.master.screenrecorder.ui

import android.os.Bundle
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.storage.MediaItem
import com.master.screenrecorder.storage.Storage
import com.master.screenrecorder.storage.Trimmer

/** Choose start and end, then save a lossless copy. The original is kept. */
class TrimActivity : BaseActivity() {

    override val secureWindow: Boolean get() = settings.libraryLock

    private lateinit var item: MediaItem
    private lateinit var video: VideoView
    private lateinit var start: SeekBar
    private lateinit var end: SeekBar
    private lateinit var startLabel: TextView
    private lateinit var endLabel: TextView
    private lateinit var progress: TextView
    private lateinit var save: TextView
    private var durationMs = 0
    private var working = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        item = Storage.getItem(this, intent)?.takeIf { it.isVideo } ?: return finish()
        setContentView(R.layout.activity_trim)
        Compat.applySystemBarPadding(findViewById(R.id.root))
        Ui.tint(findViewById(R.id.toolbar_back), R.attr.appOnSurface)
        setupToolbar(getString(R.string.trim))
        video = findViewById(R.id.video)
        start = findViewById(R.id.start)
        end = findViewById(R.id.end)
        startLabel = findViewById(R.id.start_label)
        endLabel = findViewById(R.id.end_label)
        progress = findViewById(R.id.progress)
        save = findViewById(R.id.btn_save)
        save.isEnabled = false
        save.alpha = 0.5f

        video.setOnPreparedListener { mp ->
            durationMs = mp.duration.coerceAtLeast(0)
            start.max = durationMs
            end.max = durationMs
            end.progress = durationMs
            mp.setVolume(0f, 0f)
            labels()
            save.isEnabled = durationMs > 0
            save.alpha = if (durationMs > 0) 1f else 0.5f
        }
        video.setOnErrorListener { _, _, _ ->
            Ui.toast(this, R.string.play_error)
            true
        }
        video.setVideoURI(Storage.playbackUri(item) ?: return finish())

        val l = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                // Keep at least half a second between the two handles.
                if (sb === start && value > end.progress - 500) start.progress = (end.progress - 500).coerceAtLeast(0)
                if (sb === end && value < start.progress + 500) end.progress = (start.progress + 500).coerceAtMost(durationMs)
                labels()
                video.seekTo(sb.progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) = Unit
        }
        start.setOnSeekBarChangeListener(l)
        end.setOnSeekBarChangeListener(l)
        save.setOnClickListener { runTrim() }
    }

    private fun labels() {
        startLabel.text = getString(R.string.trim_start_value, Ui.duration(start.progress.toLong()))
        endLabel.text = getString(R.string.trim_end_value, Ui.duration(end.progress.toLong()))
        start.contentDescription = startLabel.text
        end.contentDescription = endLabel.text
    }

    private fun runTrim() {
        if (working) return
        working = true
        save.isEnabled = false
        save.alpha = 0.5f
        start.isEnabled = false
        end.isEnabled = false
        progress.text = getString(R.string.trim_progress, 0)
        val app = applicationContext
        val s = start.progress.toLong()
        val e = end.progress.toLong()
        val target = item
        Ui.bg({
            Trimmer.trim(app, target, s, e) { pct -> Ui.main.post { if (!isDestroyed) progress.text = getString(R.string.trim_progress, pct) } }
        }) { ok ->
            working = false
            if (isFinishing || isDestroyed) return@bg
            if (ok == true) {
                Ui.toast(this, R.string.trim_done)
                finish()
            } else {
                progress.setText(R.string.trim_failed)
                save.isEnabled = true
                save.alpha = 1f
                start.isEnabled = true
                end.isEnabled = true
            }
        }
    }

    override fun onDestroy() {
        if (::video.isInitialized) video.stopPlayback()
        super.onDestroy()
    }
}
