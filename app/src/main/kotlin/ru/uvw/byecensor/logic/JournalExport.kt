package ru.uvw.byecensor.logic

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import ru.uvw.byecensor.ProxyService

/** Shared journal export used by the activity and the local MCP server. */
object JournalExport {
    fun text(onlyApp: Boolean): String {
        val lines = if (onlyApp) ProxyService.State.own else ProxyService.State.lines
        val events = ProxyService.State.events.joinToString("\n")
        return buildString {
            if (events.isNotBlank()) {
                appendLine(tr("=== события (последние {}) ===", ProxyService.State.events.size))
                appendLine(events)
                appendLine()
                appendLine(tr("=== журнал ==="))
            }
            append(lines.joinToString("\n").ifBlank { tr("журнал пуст") })
        }
    }

    /** Clean a folder/name pair so it cannot escape Download. */
    fun safePath(folder: String, name: String): Pair<String, String> {
        val safeFolder = folder.split('/', '\\').filter { it.isNotBlank() && it != ".." && it != "." }
            .joinToString("/")
        val safeName = name.split('/', '\\').last().takeIf { it.isNotBlank() && it != ".." }
            ?: "byecensor-journal.txt"
        return safeFolder to safeName
    }

    /** Write through MediaStore into Download: no permission needed and readable afterwards. */
    fun write(context: Context, folder: String, name: String, text: String): String? {
        val resolver = context.contentResolver
        val (safeFolder, safeName) = safePath(folder, name)
        val relative = if (safeFolder.isBlank()) "Download" else "Download/$safeFolder"
        runCatching {
            resolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(safeName, "$relative/"),
            )
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$relative/")
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
                ?: throw java.io.IOException("openOutputStream returned null")
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        // Ask MediaStore for the real name: a duplicate that escaped the delete above would be
        // renamed ("name (1).txt"), and the caller must hear the path that really exists.
        var actualName = safeName
        var actualRelative = "$relative/"
        runCatching {
            resolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    actualName = cursor.getString(0) ?: safeName
                    actualRelative = cursor.getString(1) ?: "$relative/"
                }
            }
        }
        return "/storage/emulated/0/" + actualRelative.trimEnd('/') + "/" + actualName
    }
}
