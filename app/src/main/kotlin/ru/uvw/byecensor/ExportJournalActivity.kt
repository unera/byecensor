package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Activity
import android.os.Bundle
import ru.uvw.byecensor.store.Store

/**
 * Put the journal where another app asks for it.
 *
 * The local socket is for a tool that can speak HTTP on loopback; this is for a tool that can only
 * start intents — a DSH node on the same phone, for instance. It writes the journal to a file under
 * shared storage and says where, so the caller can read it afterwards.
 *
 * No UI, no result screen: it writes, answers with the path, and finishes.
 *
 * Extras, all optional:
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
        if (!allowedCaller()) {
            finishWith(RESULT_CANCELED, null, tr("вызывать может только dshnc"))
            return
        }
        val store = Store(this)
        // a URI carries the same parameters as the extras: some callers can only open links
        // the same door exports the routing lists: `byecensor://routing?path=…` writes the YAML
        // only the two doors this activity knows; anything else is not a request we serve
        val rawHost = intent.data?.host
        val rawWhat = rawHost ?: param("what").ifBlank { "journal" }
        if (rawWhat != "journal" && rawWhat != "routing") {
            finishWith(RESULT_CANCELED, null, tr("неизвестный запрос: {}", rawWhat))
            return
        }
        val what = rawWhat
        val text = if (what == "routing") {
            ru.uvw.byecensor.logic.Routing.format(store.directDomains, store.proxyDomains)
        } else {
            val onlyApp = param("only") == "app"
            ru.uvw.byecensor.logic.JournalExport.text(onlyApp)
        }

        val (folder, name) = destination(what)
        val written = runCatching { ru.uvw.byecensor.logic.JournalExport.write(this, folder, name, text) }.getOrNull()
        if (written == null) {
            finishWith(RESULT_CANCELED, null, tr("не удалось записать файл журнала"))
            return
        }
        finishWith(RESULT_OK, written, null)
    }

    /** True only for the dshnc node (or ourselves); a browser link has another package. */
    private fun allowedCaller(): Boolean {
        val launched = if (android.os.Build.VERSION.SDK_INT >= 22) launchedFromPackage else null
        val calling = callingPackage
        return launched == "ru.uvw.dshnc" || calling == "ru.uvw.dshnc" ||
            launched == packageName || calling == packageName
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
