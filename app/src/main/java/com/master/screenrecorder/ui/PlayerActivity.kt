package com.master.screenrecorder.ui

import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.storage.MediaItem
import com.master.screenrecorder.storage.Storage

/** Built-in player (framework VideoView): play/pause, seek, speed, fullscreen. Also views screenshots. */
class PlayerActivity : BaseActivity() {

    override val secureWindow: Boolean get() = settings.libraryLock

    private lateinit var item: MediaItem
    private lateinit var video: VideoView
    private lateinit var image: ImageView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var seek: SeekBar
    private lateinit var time: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var speedBtn: TextView
    private lateinit var titleView: TextView

    private var player: MediaPlayer? = null
    private val speeds = floatArrayOf(0.5f, 1f, 1.5f, 2f)
    private var speedIndex = 1
    private var controlsShown = true
    private var fullscreen = false
    private var resumePosition = 0
    private var userSeeking = false

    private val hideControls = Runnable { if (video.isPlaying) setControls(false) }
    /** Updates the seek bar only while the controls are visible and the video plays. */
    private val progress = object : Runnable {
        override fun run() {
            if (!controlsShown || !item.isVideo) return
            if (!userSeeking) {
                val pos = video.currentPosition
                val dur = video.duration.coerceAtLeast(0)
                seek.max = dur
                seek.progress = pos
                time.text = getString(R.string.time_of, Ui.duration(pos.toLong()), Ui.duration(dur.toLong()))
            }
            if (video.isPlaying || userSeeking) Ui.main.postDelayed(this, 250L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val it = Storage.getItem(this, intent)
        if (it == null) {
            finish()
            return
        }
        item = it
        setContentView(R.layout.activity_player)
        video = findViewById(R.id.video)
        image = findViewById(R.id.image)
        topBar = findViewById(R.id.top_bar)
        bottomBar = findViewById(R.id.bottom_bar)
        seek = findViewById(R.id.seek)
        time = findViewById(R.id.time)
        playBtn = findViewById(R.id.btn_play)
        speedBtn = findViewById(R.id.btn_speed)
        titleView = findViewById(R.id.title)
        Compat.applySystemBarPadding(topBar, bottom = false)
        Compat.applySystemBarPadding(bottomBar, top = false)
        Compat.edgeToEdge(window, lightBars = false)
        titleView.text = item.name
        resumePosition = savedInstanceState?.getInt("pos", 0) ?: 0
        speedIndex = (savedInstanceState?.getInt("speed", 1) ?: 1).coerceIn(0, speeds.lastIndex)

        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_rename).setOnClickListener {
            MediaActions.rename(this, item) { name ->
                item = item.copy(name = name)
                titleView.text = name
            }
        }
        findViewById<View>(R.id.btn_delete).setOnClickListener {
            MediaActions.delete(this, listOf(item)) { finish() }
        }
        val share = findViewById<ImageButton>(R.id.btn_share)
        if (Compat.usesMediaStore()) {
            share.setOnClickListener { MediaActions.share(this, listOf(item)) }
        } else {
            share.setImageResource(R.drawable.ic_export)
            share.contentDescription = getString(R.string.export)
            share.setOnClickListener { MediaActions.startExport(this, item) }
        }
        val trim = findViewById<View>(R.id.btn_trim)
        if (item.isVideo) {
            trim.setOnClickListener {
                startActivity(Storage.putItem(Intent(this, TrimActivity::class.java), item))
            }
        } else {
            trim.visibility = View.GONE
        }

        if (item.isVideo) setupVideo() else setupImage()
    }

    private fun setupVideo() {
        val uri = Storage.playbackUri(item) ?: return finish()
        video.setOnPreparedListener { mp ->
            player = mp
            applySpeed()
            if (resumePosition > 0) video.seekTo(resumePosition)
            video.start()
            updatePlayButton()
            scheduleHide()
        }
        video.setOnCompletionListener {
            updatePlayButton()
            setControls(true)
        }
        video.setOnErrorListener { _, _, _ ->
            Ui.toast(this, R.string.play_error)
            true
        }
        video.setOnClickListener { setControls(!controlsShown) }
        video.setVideoURI(uri)

        playBtn.setOnClickListener {
            if (video.isPlaying) video.pause() else video.start()
            updatePlayButton()
            scheduleHide()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) video.seekTo(value)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true
                kickProgress()
                Ui.main.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                scheduleHide()
            }
        })
        if (Compat.canChangeSpeed()) {
            speedBtn.setOnClickListener {
                speedIndex = (speedIndex + 1) % speeds.size
                applySpeed()
                scheduleHide()
            }
        } else {
            speedBtn.visibility = View.GONE
        }
        findViewById<View>(R.id.btn_fullscreen).setOnClickListener {
            fullscreen = !fullscreen
            Compat.setImmersive(window, fullscreen)
            scheduleHide()
        }
    }

    private fun setupImage() {
        video.visibility = View.GONE
        bottomBar.visibility = View.GONE
        image.visibility = View.VISIBLE
        image.contentDescription = item.name
        image.setOnClickListener { setControls(!controlsShown) }
        val app = applicationContext
        val size = Compat.displaySize(this)
        Ui.bg({ Storage.thumbnail(app, item, size.x, size.y) }) { bmp ->
            if (bmp == null) Ui.toast(this, R.string.play_error) else image.setImageBitmap(bmp)
        }
    }

    private fun applySpeed() {
        val s = speeds[speedIndex]
        speedBtn.text = getString(R.string.speed_x, if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString())
        val mp = player ?: return
        if (!Compat.setPlaybackSpeed(mp, s)) speedBtn.visibility = View.GONE
        if (!video.isPlaying) {
            // setPlaybackSpeed starts playback on some versions; keep the user's paused state.
            try {
                if (mp.isPlaying) mp.pause()
            } catch (e: IllegalStateException) {
                // not prepared yet
            }
        }
    }

    private fun kickProgress() {
        Ui.main.removeCallbacks(progress)
        if (::item.isInitialized && item.isVideo && controlsShown) Ui.main.post(progress)
    }

    private fun updatePlayButton() {
        kickProgress()
        val playing = video.isPlaying
        playBtn.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        playBtn.contentDescription = getString(if (playing) R.string.action_pause else R.string.action_play)
    }

    private fun setControls(show: Boolean) {
        controlsShown = show
        val anim = Compat.animationsEnabled(this)
        for (bar in listOf(topBar, bottomBar)) {
            if (bar === bottomBar && !item.isVideo) continue
            if (show) {
                bar.visibility = View.VISIBLE
                if (anim) bar.animate().alpha(1f).setDuration(150).start() else bar.alpha = 1f
            } else if (anim) {
                bar.animate().alpha(0f).setDuration(200).withEndAction { bar.visibility = View.INVISIBLE }.start()
            } else {
                bar.visibility = View.INVISIBLE
            }
        }
        if (show) scheduleHide()
        kickProgress()
    }

    private fun scheduleHide() {
        Ui.main.removeCallbacks(hideControls)
        // Keep controls visible for TalkBack users; auto-hide only for touch users.
        val am = getSystemService(ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isTouchExplorationEnabled == true) return
        Ui.main.postDelayed(hideControls, 3_000L)
    }

    override fun onStart() {
        super.onStart()
        kickProgress()
    }

    override fun onStop() {
        Ui.main.removeCallbacks(progress)
        Ui.main.removeCallbacks(hideControls)
        super.onStop()
    }

    override fun onPause() {
        if (::item.isInitialized && item.isVideo) {
            resumePosition = video.currentPosition
            video.pause()
            updatePlayButton()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("pos", resumePosition)
        outState.putInt("speed", speedIndex)
    }

    override fun onDestroy() {
        if (::video.isInitialized) video.stopPlayback()
        player = null
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == MediaActions.REQ_EXPORT) {
            if (resultCode == RESULT_OK) MediaActions.finishExport(this, item, data?.data)
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }
}
