package ru.uvw.byecensor

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * The journal, written where another app can read it.
 *
 * The screen and the share sheet are for a person; this file is for someone debugging from a
 * computer. It cannot live in the app's own directory — that is a sandbox no other app can enter —
 * so it goes to the shared Downloads folder through MediaStore, which needs no permission and puts
 * the file where a file manager (or a tool like this one) will find it: `Download/DSH/`.
 *
 * Written every few seconds while the proxy runs: a journal that exists only while the screen is
 * open is exactly the journal that is missing when something goes wrong in the background.
 */
object JournalFile {
    private const val NAME = "byecensor-journal.txt"
    private const val FOLDER = "Download/DSH"

    @Volatile private var uri: Uri? = null
    @Volatile private var broken = false

    fun write(context: Context, text: String) {
        if (broken) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        runCatching {
            val resolver = context.contentResolver
            val target = uri ?: insert(context).also { uri = it } ?: return
            val stream = resolver.openOutputStream(target, "wt") ?: throw IllegalStateException("нет потока")
            stream.use { it.write(text.toByteArray()) }
        }.onFailure {
            // a second attempt with a fresh file: the old one may have been deleted by a cleaner
            broken = uri == null
            uri = null
        }
    }

    private fun insert(context: Context): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, NAME)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
        }
        context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }.getOrNull()
}
