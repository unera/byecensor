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

    /** Write through MediaStore into Download: no permission needed and readable afterwards. */
    fun write(context: Context, folder: String, name: String, text: String): String? {
        val resolver = context.contentResolver
        val safeFolder = folder.split('/', '\\').filter { it.isNotBlank() && it != ".." && it != "." }
            .joinToString("/")
        val safeName = name.split('/', '\\').last().takeIf { it.isNotBlank() && it != ".." }
            ?: "byecensor-journal.txt"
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
        resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: return null
        return "/storage/emulated/0/$relative/$safeName"
    }
}
