package com.master.screenrecorder.ui

import android.app.Activity
import android.os.Bundle
import com.master.screenrecorder.recorder.RecorderService

/**
 * Invisible (Theme.NoDisplay), not exported. Our notification's Screenshot action opens it so
 * Android collapses the notification shade before the frame is grabbed. It only forwards the
 * command to the service while a recording is running, then finishes at once.
 */
class ScreenshotActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == RecorderService.ACTION_SCREENSHOT) {
            RecorderService.send(this, RecorderService.ACTION_SCREENSHOT)
        }
        finish()
    }
}
