package com.master.screenrecorder.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import com.master.screenrecorder.Compat
import com.master.screenrecorder.R
import com.master.screenrecorder.storage.MediaItem
import com.master.screenrecorder.storage.Storage

/** Rename, delete, share and export, shared by the library and the player. All need an explicit tap. */
object MediaActions {

    const val REQ_EXPORT = 40

    /** System share sheet with a temporary read grant on the MediaStore URI (Android 10+). */
    fun share(a: Activity, items: List<MediaItem>) {
        val uris = items.mapNotNull { it.uri }
        if (uris.isEmpty()) {
            Ui.toast(a, R.string.share_legacy_hint)
            return
        }
        val chooser = if (uris.size == 1) {
            Storage.shareIntent(items.first { it.uri != null })
        } else {
            val send = Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType(if (items.all { it.isVideo }) Storage.MIME_VIDEO else "*/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val clip = ClipData.newRawUri("", uris[0])
            for (u in uris.drop(1)) clip.addItem(ClipData.Item(u))
            send.clipData = clip
            Intent.createChooser(send, null)
        } ?: return
        try {
            a.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            Ui.toast(a, R.string.no_share_target)
        }
    }

    fun rename(a: Activity, item: MediaItem, done: (String) -> Unit) {
        val ext = if (item.isVideo) ".mp4" else ".png"
        val edit = EditText(a)
        edit.setText(item.name.removeSuffix(ext))
        edit.setSelectAllOnFocus(true)
        edit.isSingleLine = true
        // No suggestions and no personalised learning: titles stay out of keyboard history.
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        edit.imeOptions = Compat.noPersonalizedLearningImeFlag()
        edit.contentDescription = a.getString(R.string.rename_hint)
        val frame = FrameLayout(a)
        val p = Ui.dp(a, 24)
        frame.setPadding(p, Ui.dp(a, 8), p, 0)
        frame.addView(edit)
        Ui.dialog(a).setTitle(R.string.rename).setView(frame)
            .setPositiveButton(R.string.save) { _, _ ->
                val wanted = edit.text.toString()
                val app = a.applicationContext
                Ui.bg({ Storage.rename(app, item, wanted) }) { newName ->
                    if (newName == null) Ui.toast(a, R.string.rename_failed) else done(newName)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    fun delete(a: Activity, items: List<MediaItem>, done: () -> Unit) {
        if (items.isEmpty()) return
        val msg = if (items.size == 1) a.getString(R.string.delete_one, items[0].name)
        else a.resources.getQuantityString(R.plurals.delete_many, items.size, items.size)
        Ui.dialog(a).setTitle(R.string.delete).setMessage(msg)
            .setPositiveButton(R.string.delete) { _, _ ->
                val app = a.applicationContext
                Ui.bg({ items.count { Storage.delete(app, it) } }) { n ->
                    items.forEach { Ui.clearThumb(it.key + ":" + it.name) }
                    if ((n ?: 0) < items.size) Ui.toast(a, R.string.delete_failed)
                    done()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Android 5-9: copy a private recording to a place the user picks (system file picker). */
    fun startExport(a: Activity, item: MediaItem) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(if (item.isVideo) Storage.MIME_VIDEO else Storage.MIME_IMAGE)
            .putExtra(Intent.EXTRA_TITLE, item.name)
        try {
            a.startActivityForResult(i, REQ_EXPORT)
        } catch (e: ActivityNotFoundException) {
            Ui.toast(a, R.string.export_unavailable)
        }
    }

    fun finishExport(a: Activity, item: MediaItem, dest: Uri?) {
        if (dest == null) return
        val app = a.applicationContext
        Ui.bg({ Storage.exportTo(app, item, dest) }) { ok ->
            Ui.toast(a, if (ok == true) R.string.export_done else R.string.export_failed)
        }
    }
}
