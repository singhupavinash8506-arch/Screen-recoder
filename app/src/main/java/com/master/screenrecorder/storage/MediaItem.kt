package com.master.screenrecorder.storage

import android.net.Uri
import java.io.File

/**
 * One recording or screenshot. On Android 10+ it is a MediaStore row we own ([uri]); on
 * Android 5-9 it is a file in app-private storage ([file]). Never both.
 */
data class MediaItem(
    val key: String,
    val uri: Uri?,
    val file: File?,
    val name: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateMs: Long,
    val isVideo: Boolean
)
