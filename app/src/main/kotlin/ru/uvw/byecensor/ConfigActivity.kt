package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Activity
import android.os.Bundle
import ru.uvw.byecensor.logic.AppSettings
import ru.uvw.byecensor.store.Store

/**
 * Change a few app settings from another app through an activity intent (no UI).
 *
 * Only the companion dshnc node may call this activity: the caller package is checked before
 * anything is read or written (the exported activity exists for dshnc, not for every app).
 * Action: `ru.uvw.byecensor.CONFIGURE` (or link `byecensor://config?...`).
 */
class ConfigActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!allowedCaller()) {
            finishWith(RESULT_CANCELED, tr("вызывать может только dshnc"))
            return
        }
        val store = Store(this)
        val values = LinkedHashMap<String, Any?>()
        for (key in AppSettings.KEYS) {
            val value = param(key)
            if (value.isNotBlank()) values[key] = value
        }
        try {
            // Validate the MCP parameters before applying anything, so a bad mcpPort/token does
            // not leave the other settings partially changed.
            val newPort = param("mcpPort").takeIf { it.isNotBlank() }?.let { value ->
                val port = value.trim().toIntOrNull() ?: error(tr("mcpPort: нужно число"))
                if (port != 0 && port !in 1024..65535) error(tr("mcpPort: 0 или от 1024 до 65535"))
                port
            }
            val newToken = param("mcpToken").takeIf { it.isNotBlank() }?.trim()?.let {
                if (it.length !in 8..512) error(tr("mcpToken: от 8 до 512 символов"))
                it
            }
            val newCallback = param("callbackPackage").takeIf { it.isNotBlank() }?.trim()?.let {
                if (!it.matches(Regex("[A-Za-z0-9_.]+"))) error(tr("callbackPackage: неверное имя пакета"))
                it
            }
            val effectivePort = newPort ?: store.mcpPort
            val effectiveToken = newToken ?: store.mcpToken
            if (effectivePort > 0 && effectiveToken.length < 8) {
                error(tr("для MCP нужен токен не короче 8 символов"))
            }
            val applied = AppSettings.apply(store, values)
            val changed = applied.changed.toMutableList()
            var mcpChanged = false
            if (newPort != null && newPort != store.mcpPort) {
                store.mcpPort = newPort
                changed += "mcpPort"
                mcpChanged = true
            }
            if (newToken != null && newToken != store.mcpToken) {
                store.mcpToken = newToken
                changed += "mcpToken"
                mcpChanged = true
            }
            if (newCallback != null && newCallback != store.mcpCallbackPackage) {
                store.mcpCallbackPackage = newCallback
                changed += "callbackPackage"
                mcpChanged = true
            }
            if (changed.isEmpty()) {
                finishWith(RESULT_CANCELED, tr("нечего менять"))
                return
            }
            if (applied.kernel.isNotEmpty()) {
                store.configDirty = true
                if (ProxyService.State.running) {
                    runCatching {
                        ProxyService.reload(this, tr("настройка через активити {}", applied.changed.joinToString(",")))
                    }
                }
            }
            if (mcpChanged) McpServer.restart(this)
            finishWith(RESULT_OK, changed.joinToString(","))
        } catch (error: Throwable) {
            finishWith(RESULT_CANCELED, error.message ?: error.javaClass.simpleName)
        }
    }

    /** True only for the dshnc node (or ourselves); a browser link has another package. */
    private fun allowedCaller(): Boolean {
        val launched = if (android.os.Build.VERSION.SDK_INT >= 22) launchedFromPackage else null
        val calling = callingPackage
        return launched == "ru.uvw.dshnc" || calling == "ru.uvw.dshnc" ||
            launched == packageName || calling == packageName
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
