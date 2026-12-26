package ru.uvw.byecensor

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import ru.uvw.byecensor.logic.ConfigApi
import ru.uvw.byecensor.store.Store

/**
 * The binder entry for configuration from the companion node.
 *
 * Unlike an activity started from another app's Service context, a ContentProvider.call()
 * carries the caller's real uid — the kernel sets it on the binder transaction. That works on
 * every Android version and is not subject to the background-activity-start restriction.
 * Authority: `content://ru.uvw.byecensor.config`, method `configure`.
 */
class ConfigProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = context ?: error("контекст недоступен")
        requireCaller(context)
        if (method != "configure") throw IllegalArgumentException("неизвестный метод: $method")
        val args = extras ?: Bundle()
        // Extras may carry an int (mcpPort) or a string: normalize everything to text.
        val result = ConfigApi.apply(context, Store(context)) { key -> args.get(key)?.toString().orEmpty() }
        return Bundle().apply {
            putBoolean("ok", result.ok)
            putString("result", result.message)
            putStringArrayList("changed", ArrayList(result.changed))
        }
    }

    private fun requireCaller(context: Context) {
        val uid = Binder.getCallingUid()
        if (uid == android.os.Process.myUid()) return
        val packages = context.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        if ("ru.uvw.dshnc" !in packages) throw SecurityException("вызывать может только dshnc")
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
