package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Activity
import android.os.Bundle
import ru.uvw.byecensor.logic.AppSettings
import ru.uvw.byecensor.store.Store

/**
 * Change a few app settings from another app through an activity intent (no UI).
 *
 * Action: `ru.uvw.byecensor.CONFIGURE` (or link `byecensor://config?...`). Supported parameters
 * (extras or URI query):
 * - `subscription`, `speedUrl` — URLs;
 * - `byedpiArgs`;
 * - `byedpiEnabled`, `muxEnabled`, `viaServer` — true/false/1/0;
 * - `port`, `httpPort`;
 * - `mcpPort`, `mcpToken`, `callbackPackage` — local MCP server settings.
 * Returns `result` with the list of changed keys.
 */
class ConfigActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store(this)
        val values = LinkedHashMap<String, Any?>()
        for (key in AppSettings.KEYS) {
            val value = param(key)
            if (value.isNotBlank()) values[key] = value
        }
        val changed = mutableListOf<String>()
        var mcpChanged = false
        try {
            val applied = AppSettings.apply(store, values)
            changed += applied.changed
            if (applied.kernel.isNotEmpty()) {
                store.configDirty = true
                if (ProxyService.State.running) {
                    runCatching {
                        ProxyService.reload(this, tr("настройка через активити {}", applied.changed.joinToString(",")))
                    }
                }
            }
            param("mcpPort").takeIf { it.isNotBlank() }?.let { value ->
                val port = value.trim().toIntOrNull() ?: error(tr("mcpPort: нужно число"))
                if (port != 0 && port !in 1024..65535) error(tr("mcpPort: 0 или от 1024 до 65535"))
                store.mcpPort = port
                changed += "mcpPort"
                mcpChanged = true
            }
            param("mcpToken").takeIf { it.isNotBlank() }?.let {
                store.mcpToken = it.trim()
                changed += "mcpToken"
                mcpChanged = true
            }
            param("callbackPackage").takeIf { it.isNotBlank() }?.let {
                store.mcpCallbackPackage = it.trim()
                changed += "callbackPackage"
                mcpChanged = true
            }
        } catch (error: Throwable) {
            finishWith(RESULT_CANCELED, error.message ?: error.javaClass.simpleName)
            return
        }
        if (changed.isEmpty()) {
            finishWith(RESULT_CANCELED, tr("нечего менять"))
            return
        }
        if (mcpChanged) McpServer.restart(this)
        finishWith(RESULT_OK, changed.joinToString(","))
    }

    private fun param(name: String): String =
        intent.data?.getQueryParameter(name) ?: intent.getStringExtra(name).orEmpty()

    private fun finishWith(result: Int, message: String) {
        setResult(result, android.content.Intent().putExtra("result", message))
        if (result != RESULT_OK) {
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
