package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Activity
import android.content.ContentValues
import android.os.Bundle
import android.provider.MediaStore
import ru.uvw.byecensor.store.Store
import java.security.MessageDigest

/**
 * Put the journal where another app asks for it.
 *
 * The local socket is for a tool that can speak HTTP on loopback; this is for a tool that can only
 * start intents — a DSH node on the same phone, for instance. It writes the journal to a file under
 * shared storage and says where, so the caller can read it afterwards.
 *
 * The door needs the installation's token: an exported activity that any app can start must not
 * hand out a log of everything the phone resolved just because somebody asked. No UI, no result
 * screen: it writes, answers with the path, and finishes.
 *
 * Extras, all optional except the token:
 * - `token`  — the token from the app's own journal settings;
 * - `path`   — absolute path under /storage/emulated/0/Download, e.g.
 *              `/storage/emulated/0/Download/DSH/journal.txt`;
 * - `folder` — relative folder under Download when `path` is not given (default `ByeCensor`);
 * - `name`   — file name when `path` is not given (default `byecensor-journal.txt`);
 * - `only`   — `app` to leave out per-connection lines.
 *
 * Returns `path` and `bytes` in the result data.
 */
class ExportJournalActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store(this)
        // a URI carries the same parameters as the extras: some callers can only open links
        val token = param("token")
        if (token.isEmpty() ||
            !MessageDigest.isEqual(token.toByteArray(), store.journalToken.toByteArray())
        ) {
            finishWith(RESULT_CANCELED, null, tr("токен журнала не совпал"))
            return
        }
        // the same door exports the routing lists: `byecensor://routing?path=…` writes the YAML
        // only the two doors this activity knows; anything else is not a request we serve
        val what = (intent.data?.host ?: param("what").ifBlank { "journal" })
            .takeIf { it == "journal" || it == "routing" } ?: "journal"
        val text = if (what == "routing") {
            ru.uvw.byecensor.logic.Routing.format(store.directDomains, store.proxyDomains)
        } else {
            val onlyApp = param("only") == "app"
            val lines = if (onlyApp) ProxyService.State.own else ProxyService.State.lines
            // events first: they are short, they are what one reads after an incident, and in the
            // journal proper they are buried under per-connection lines within minutes
            val events = ProxyService.State.events.joinToString("\n")
            buildString {
                if (events.isNotBlank()) {
                    appendLine(tr("=== события (последние {}) ===", ProxyService.State.events.size))
                    appendLine(events)
                    appendLine()
                    appendLine(tr("=== журнал ==="))
                }
                append(lines.joinToString("\n").ifBlank { tr("журнал пуст") })
            }
        }

        val (folder, name) = destination(what)
        val written = runCatching { write(folder, name, text) }.getOrNull()
        if (written == null) {
            finishWith(RESULT_CANCELED, null, tr("не удалось записать файл журнала"))
            return
        }
        finishWith(RESULT_OK, written, null)
    }

    /** A parameter from the URI query when the call is a link, otherwise from the extras. */
    private fun param(name: String): String =
        intent.data?.getQueryParameter(name) ?: intent.getStringExtra(name).orEmpty()

    /** `path` wins when it points under Download; otherwise the folder and the name are used. */
    private fun destination(what: String): Pair<String, String> {
        val path = param("path").trim()
        val prefix = "/storage/emulated/0/Download/"
        if (path.startsWith(prefix) && path.length > prefix.length) {
            val relative = path.removePrefix(prefix)
            val folder = relative.substringBeforeLast('/', "")
            val name = relative.substringAfterLast('/')
            if (name.isNotBlank()) return folder to name
        }
        val folder = param("folder").trim().takeUnless { it.isNullOrBlank() }
            ?: "ByeCensor"
        val name = param("name").trim().takeUnless { it.isNullOrBlank() }
            ?: if (what == "routing") "routing.yaml" else "byecensor-journal.txt"
        return folder to name
    }

    /** Write through MediaStore: no permission needed, and the caller can read the file after. */
    private fun write(folder: String, name: String, text: String): String? {
        val resolver = contentResolver
        val safeFolder = folder.split('/', '\\').filter { it.isNotBlank() && it != ".." && it != "." }
            .joinToString("/")
        val safeName = name.split('/', '\\').last().takeIf { it.isNotBlank() && it != ".." }
            ?: "byecensor-journal.txt"
        val relative = if (safeFolder.isBlank()) "Download" else "Download/$safeFolder"
        // the same name twice is what a repeated export does: drop the previous copy, so the caller
        // always reads the journal it just asked for and not the one from an hour ago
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
            // MediaStore stores the path with a trailing slash and matches the delete above
            // against that form; writing the same form here is what makes the replacement work
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$relative/")
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: return null
        return "/storage/emulated/0/$relative/$safeName"
    }

    private fun finishWith(result: Int, path: String?, error: String?) {
        if (path != null) {
            setResult(result, android.content.Intent().putExtra("path", path))
        } else {
            setResult(result)
        }
        if (error != null) android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_SHORT).show()
        finish()
    }
}
