package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Activity
import android.os.Bundle
import ru.uvw.byecensor.logic.CallerCheck
import ru.uvw.byecensor.logic.ConfigApi
import ru.uvw.byecensor.store.Store

/**
 * Change a few app settings from another app through an activity intent (no UI).
 *
 * Kept for compatibility; the binder entry is ConfigProvider. Only the companion dshnc node
 * may call this activity: the caller package is checked before anything is read or written.
 * Action: `ru.uvw.byecensor.CONFIGURE` (or link `byecensor://config?...`).
 */
class ConfigActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!CallerCheck.allows(callingPackage, packageName)) {
            finishWith(RESULT_CANCELED, tr("вызывать может только dshnc"))
            return
        }
        val result = ConfigApi.apply(this, Store(this)) { name ->
            intent.data?.getQueryParameter(name) ?: intent.getStringExtra(name).orEmpty()
        }
        finishWith(if (result.ok) RESULT_OK else RESULT_CANCELED, result.message)
    }

    private fun finishWith(result: Int, message: String) {
        setResult(result, android.content.Intent().putExtra("result", message))
        if (result != RESULT_OK) {
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
