package com.master.screenrecorder.storage

import android.annotation.TargetApi
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Size
import com.master.screenrecorder.Compat
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * All file access. No storage permission is used anywhere:
 *  - Android 10+: MediaStore (Movies/ScreenRec, Pictures/ScreenRec) with the IS_PENDING pattern.
 *    Without READ permission we only ever see rows this app created.
 *  - Android 5-9: app-private internal storage (filesDir). Other apps cannot read it, even with
 *    READ_EXTERNAL_STORAGE. Users copy a file out with "Export" (system file picker, SAF).
 * Never getExternalStorageDirectory(), never cacheDir, never file:// URIs leaving the app.
 */
object Storage {

    const val FOLDER = "ScreenRec"
    const val MIN_FREE_TO_START = 200L * 1024 * 1024
    const val MIN_FREE_DURING = 100L * 1024 * 1024
    const val MIME_VIDEO = "video/mp4"
    const val MIME_IMAGE = "image/png"
    private const val PART = ".part"
    private const val MAX_NAME = 80

    private val VIDEO_PATH = Environment.DIRECTORY_MOVIES + "/" + FOLDER
    private val IMAGE_PATH = Environment.DIRECTORY_PICTURES + "/" + FOLDER

    // ---- Paths and space ---------------------------------------------------------------------

    private fun legacyDir(ctx: Context, sub: String): File =
        File(ctx.filesDir, sub).apply { if (!exists()) mkdirs() }

    private fun legacyVideos(ctx: Context) = legacyDir(ctx, "recordings")
    private fun legacyImages(ctx: Context) = legacyDir(ctx, "screenshots")

    /** Free bytes on the volume recordings go to. */
    fun freeBytes(ctx: Context): Long =
        if (Compat.usesMediaStore()) {
            Compat.freeBytes(ctx.getExternalFilesDir(null) ?: ctx.filesDir)
        } else {
            Compat.freeBytes(ctx.filesDir)
        }

    fun newVideoName(): String = "ScreenRec_" + stamp() + ".mp4"
    fun newImageName(): String = "Screenshot_" + stamp() + ".png"

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** Removes path separators and characters that file systems reject; keeps the extension. */
    fun sanitizeName(input: String, ext: String): String? {
        var base = input.trim()
        if (base.endsWith(ext, ignoreCase = true)) base = base.dropLast(ext.length)
        base = base.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ')
        if (base.isEmpty()) return null
        if (base.length > MAX_NAME) base = base.take(MAX_NAME)
        return base + ext
    }

    // ---- Output targets ----------------------------------------------------------------------

    /** A file being written. Commit when valid, discard otherwise. */
    class OutputTarget internal constructor(
        val uri: Uri?,
        private val partFile: File?,
        private val finalFile: File?,
        private val resolver: ContentResolver
    ) {
        private var pfd: ParcelFileDescriptor? = null
        private var finished = false

        /** Legacy only: a real path (MediaMuxer before Android 8 needs one). */
        val legacyPath: String? get() = partFile?.path

        @Throws(IOException::class)
        fun fd(): FileDescriptor {
            pfd?.let { return it.fileDescriptor }
            val opened = if (uri != null) {
                resolver.openFileDescriptor(uri, "rw") ?: throw IOException("openFileDescriptor returned null")
            } else {
                ParcelFileDescriptor.open(
                    partFile,
                    ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_TRUNCATE
                )
            }
            pfd = opened
            return opened.fileDescriptor
        }

        fun closeFd() {
            try {
                pfd?.close()
            } catch (e: IOException) {
                // ignore
            }
            pfd = null
        }

        /** Makes the file visible (IS_PENDING=0 or rename .part). @return false if that failed. */
        fun commit(): Boolean {
            closeFd()
            if (finished) return false
            finished = true
            return try {
                if (uri != null) {
                    publish(resolver, uri)
                } else {
                    val ok = partFile != null && finalFile != null && partFile.renameTo(finalFile)
                    if (!ok) partFile?.delete()
                    ok
                }
            } catch (e: RuntimeException) {
                discardQuietly()
                false
            }
        }

        /** Deletes the unfinished row or file so no partial recording is left behind. */
        fun discard() {
            closeFd()
            if (finished) return
            finished = true
            discardQuietly()
        }

        private fun discardQuietly() {
            try {
                if (uri != null) resolver.delete(uri, null, null) else partFile?.delete()
            } catch (e: RuntimeException) {
                // ignore; orphan cleanup at next launch removes it
            }
        }
    }

    @Throws(IOException::class)
    fun createVideo(ctx: Context, name: String): OutputTarget = create(ctx, name, true)

    @Throws(IOException::class)
    fun createImage(ctx: Context, name: String): OutputTarget = create(ctx, name, false)

    @Throws(IOException::class)
    private fun create(ctx: Context, name: String, video: Boolean): OutputTarget {
        val r = ctx.contentResolver
        if (Compat.usesMediaStore()) {
            val uri = insertPending(r, name, video) ?: throw IOException("MediaStore insert failed")
            return OutputTarget(uri, null, null, r)
        }
        val dir = if (video) legacyVideos(ctx) else legacyImages(ctx)
        val finalFile = uniqueFile(dir, name)
        return OutputTarget(null, File(dir, finalFile.name + PART), finalFile, r)
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (f.exists()) f = File(dir, "$base ($i)$ext").also { i++ }
        return f
    }

    @TargetApi(29)
    private fun collection(video: Boolean): Uri =
        if (video) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }

    @TargetApi(29)
    private fun insertPending(r: ContentResolver, name: String, video: Boolean): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (video) MIME_VIDEO else MIME_IMAGE)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) VIDEO_PATH else IMAGE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return r.insert(collection(video), v)
    }

    @TargetApi(29)
    private fun publish(r: ContentResolver, uri: Uri): Boolean {
        val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        return r.update(uri, v, null, null) > 0
    }

    // ---- Orphan cleanup ----------------------------------------------------------------------

    /**
     * Deletes unfinished recordings left by a crash or a killed process.
     * Call only when no recording is running (RecorderState is IDLE). Background thread.
     * Only entries created before [cutoffMs] are removed, so a recording that starts while the
     * cleanup runs is never touched.
     */
    fun cleanupOrphans(ctx: Context, cutoffMs: Long = System.currentTimeMillis()): Int {
        var removed = 0
        if (Compat.usesMediaStore()) {
            removed += cleanupPending(ctx.contentResolver, true, cutoffMs / 1000L)
            removed += cleanupPending(ctx.contentResolver, false, cutoffMs / 1000L)
        } else {
            for (dir in listOf(legacyVideos(ctx), legacyImages(ctx))) {
                dir.listFiles()?.filter { it.name.endsWith(PART) && it.lastModified() < cutoffMs }
                    ?.forEach { if (it.delete()) removed++ }
            }
        }
        return removed
    }

    @Suppress("DEPRECATION")
    @TargetApi(29)
    private fun cleanupPending(r: ContentResolver, video: Boolean, cutoffSec: Long): Int {
        val base = collection(video)
        val ids = ArrayList<Long>()
        val sel = MediaStore.MediaColumns.IS_PENDING + "=1 AND " + MediaStore.MediaColumns.RELATIVE_PATH +
            " LIKE ? AND " + MediaStore.MediaColumns.DATE_ADDED + " < ?"
        val args = arrayOf((if (video) VIDEO_PATH else IMAGE_PATH) + "%", cutoffSec.toString())
        val proj = arrayOf(MediaStore.MediaColumns._ID)
        try {
            val c = if (Compat.hasQueryMatchPending()) {
                val q = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
                }
                r.query(base, proj, q, null)
            } else {
                r.query(MediaStore.setIncludePending(base), proj, sel, args, null)
            }
            c?.use { while (it.moveToNext()) ids.add(it.getLong(0)) }
        } catch (e: RuntimeException) {
            return 0
        }
        var n = 0
        for (id in ids) {
            try {
                n += r.delete(ContentUris.withAppendedId(base, id), null, null)
            } catch (e: RuntimeException) {
                // ignore
            }
        }
        return n
    }

    // ---- Listing -----------------------------------------------------------------------------

    /** Newest first. Background thread. */
    fun list(ctx: Context): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        if (Compat.usesMediaStore()) {
            out += queryOwned(ctx.contentResolver, true)
            out += queryOwned(ctx.contentResolver, false)
        } else {
            legacyVideos(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".mp4") }?.forEach {
                out += MediaItem("f:" + it.name, null, it, it.name, it.length(), legacyDuration(it), it.lastModified(), true)
            }
            legacyImages(ctx).listFiles()?.filter { it.isFile && it.name.endsWith(".png") }?.forEach {
                out += MediaItem("i:" + it.name, null, it, it.name, it.length(), 0L, it.lastModified(), false)
            }
        }
        out.sortByDescending { it.dateMs }
        return out
    }

    @TargetApi(29)
    private fun queryOwned(r: ContentResolver, video: Boolean): List<MediaItem> {
        val base = collection(video)
        val proj = if (video) {
            arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED, MediaStore.Video.VideoColumns.DURATION
            )
        } else {
            arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED
            )
        }
        val sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"
        val args = arrayOf((if (video) VIDEO_PATH else IMAGE_PATH) + "%")
        val list = ArrayList<MediaItem>()
        try {
            r.query(base, proj, sel, args, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val uri = ContentUris.withAppendedId(base, id)
                    list += MediaItem(
                        key = (if (video) "v:" else "p:") + id,
                        uri = uri,
                        file = null,
                        name = c.getString(1) ?: "",
                        sizeBytes = c.getLong(2),
                        durationMs = if (video) c.getLong(4) else 0L,
                        dateMs = c.getLong(3) * 1000L,
                        isVideo = video
                    )
                }
            }
        } catch (e: RuntimeException) {
            // storage unavailable: show an empty library rather than crash
        }
        return list
    }

    private fun legacyDuration(f: File): Long {
        val m = MediaMetadataRetriever()
        return try {
            m.setDataSource(f.path)
            m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: RuntimeException) {
            0L
        } finally {
            try { m.release() } catch (_: Exception) {}
        }
    }

    /** Fills in a missing duration (MediaStore scans asynchronously). Background thread. */
    fun durationOf(ctx: Context, item: MediaItem): Long {
        if (!item.isVideo) return 0L
        if (item.durationMs > 0) return item.durationMs
        val m = MediaMetadataRetriever()
        return try {
            if (item.uri != null) m.setDataSource(ctx, item.uri) else m.setDataSource(item.file?.path)
            m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: RuntimeException) {
            0L
        } finally {
            try { m.release() } catch (_: Exception) {}
        }
    }

    // ---- Thumbnails --------------------------------------------------------------------------

    /** Background thread. */
    @Suppress("DEPRECATION")
    fun thumbnail(ctx: Context, item: MediaItem, w: Int, h: Int): Bitmap? = try {
        when {
            item.uri != null -> loadThumb(ctx.contentResolver, item.uri, w, h)
            item.file != null && item.isVideo ->
                ThumbnailUtils.createVideoThumbnail(item.file.path, MediaStore.Video.Thumbnails.MINI_KIND)
            item.file != null -> decodeSampled(item.file, w, h)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    @TargetApi(29)
    private fun loadThumb(r: ContentResolver, uri: Uri, w: Int, h: Int): Bitmap =
        r.loadThumbnail(uri, Size(w, h), null)

    private fun decodeSampled(f: File, w: Int, h: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    // ---- Passing items between our own (non-exported) screens ------------------------------

    private const val X_URI = "com.master.screenrecorder.extra.ITEM_URI"
    private const val X_FILE = "com.master.screenrecorder.extra.ITEM_FILE"
    private const val X_VIDEO = "com.master.screenrecorder.extra.ITEM_VIDEO"
    private const val X_NAME = "com.master.screenrecorder.extra.ITEM_NAME"
    private const val X_SIZE = "com.master.screenrecorder.extra.ITEM_SIZE"
    private const val X_DURATION = "com.master.screenrecorder.extra.ITEM_DURATION"
    private const val X_DATE = "com.master.screenrecorder.extra.ITEM_DATE"

    fun putItem(i: Intent, item: MediaItem): Intent = i
        .putExtra(X_URI, item.uri?.toString())
        .putExtra(X_FILE, item.file?.name)
        .putExtra(X_VIDEO, item.isVideo)
        .putExtra(X_NAME, item.name)
        .putExtra(X_SIZE, item.sizeBytes)
        .putExtra(X_DURATION, item.durationMs)
        .putExtra(X_DATE, item.dateMs)

    /**
     * Rebuilds an item from extras and validates it: only MediaStore content:// URIs, or a plain
     * file name inside our own private folders (no paths, no "..").
     */
    fun getItem(ctx: Context, i: Intent): MediaItem? {
        val video = i.getBooleanExtra(X_VIDEO, true)
        val name = i.getStringExtra(X_NAME) ?: return null
        val uriStr = i.getStringExtra(X_URI)
        val fileName = i.getStringExtra(X_FILE)
        var uri: Uri? = null
        var file: File? = null
        if (uriStr != null && Compat.usesMediaStore()) {
            val u = Uri.parse(uriStr)
            if (u.scheme != ContentResolver.SCHEME_CONTENT || u.authority != MediaStore.AUTHORITY) return null
            uri = u
        } else if (fileName != null && !Compat.usesMediaStore()) {
            if (fileName.contains('/') || fileName.contains("..")) return null
            val dir = if (video) legacyVideos(ctx) else legacyImages(ctx)
            val f = File(dir, fileName)
            val inside = try {
                f.canonicalFile.parentFile == dir.canonicalFile
            } catch (e: IOException) {
                false
            }
            if (!inside || !f.isFile) return null
            file = f
        } else {
            return null
        }
        return MediaItem(
            key = (uri?.toString() ?: ("f:" + fileName)),
            uri = uri,
            file = file,
            name = name,
            sizeBytes = i.getLongExtra(X_SIZE, 0L),
            durationMs = i.getLongExtra(X_DURATION, 0L),
            dateMs = i.getLongExtra(X_DATE, 0L),
            isVideo = video
        )
    }

    // ---- Actions -----------------------------------------------------------------------------

    /** Uri for in-app playback/viewing only. A file Uri never leaves the app. */
    fun playbackUri(item: MediaItem): Uri? = item.uri ?: item.file?.let { Uri.fromFile(it) }

    /** Background thread. @return the new display name, or null on failure. */
    fun rename(ctx: Context, item: MediaItem, newName: String): String? {
        val ext = if (item.isVideo) ".mp4" else ".png"
        val clean = sanitizeName(newName, ext) ?: return null
        return try {
            if (item.uri != null) {
                val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, clean) }
                if (ctx.contentResolver.update(item.uri, v, null, null) > 0) clean else null
            } else {
                val f = item.file ?: return null
                val target = File(f.parentFile, clean)
                if (target.exists()) null else if (f.renameTo(target)) clean else null
            }
        } catch (e: RuntimeException) {
            null
        }
    }

    /** Background thread. */
    fun delete(ctx: Context, item: MediaItem): Boolean = try {
        if (item.uri != null) ctx.contentResolver.delete(item.uri, null, null) > 0 else item.file?.delete() == true
    } catch (e: RuntimeException) {
        false
    }

    /**
     * Share through the system share sheet with a temporary read grant on the MediaStore
     * content:// URI (Android 10+). Null on older versions: there is no content:// URI without
     * a provider, and the rules forbid both a provider and file:// URIs. Use [exportTo] there.
     */
    fun shareIntent(item: MediaItem): Intent? {
        val uri = item.uri ?: return null
        val send = Intent(Intent.ACTION_SEND)
            .setType(if (item.isVideo) MIME_VIDEO else MIME_IMAGE)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri("", uri)
        return Intent.createChooser(send, null)
    }

    /** Copies a private file to a destination the user picked in the system file picker. Background thread. */
    fun exportTo(ctx: Context, item: MediaItem, dest: Uri): Boolean {
        val src = item.file ?: return false
        return try {
            ctx.contentResolver.openOutputStream(dest, "w")?.use { out ->
                src.inputStream().use { it.copyTo(out, 64 * 1024) }
                true
            } ?: false
        } catch (e: Exception) {
            false
        }
    }
}
