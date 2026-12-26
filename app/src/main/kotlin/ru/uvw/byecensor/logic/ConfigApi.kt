package ru.uvw.byecensor.logic

import android.content.Context
import ru.uvw.byecensor.McpServer
import ru.uvw.byecensor.ProxyService
import ru.uvw.byecensor.store.Store

/**
 * Applying a configuration request from dshnc.
 *
 * Shared by ConfigActivity (the old intent entry) and ConfigProvider (the binder entry that
 * identifies the caller by uid). The parameters are the same in both: AppSettings keys plus
 * mcpPort, mcpToken and callbackPackage.
 */
object ConfigApi {
    data class Result(val ok: Boolean, val message: String, val changed: List<String>)

    fun apply(context: Context, store: Store, param: (String) -> String): Result {
        val values = LinkedHashMap<String, Any?>()
        for (key in AppSettings.KEYS) {
            val value = param(key)
            if (value.isNotBlank()) values[key] = value
        }
        return try {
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
            if (changed.isEmpty()) return Result(false, tr("нечего менять"), emptyList())
            if (applied.kernel.isNotEmpty()) {
                store.configDirty = true
                if (ProxyService.State.running) {
                    runCatching {
                        ProxyService.reload(context, tr("настройка через активити {}", applied.changed.joinToString(",")))
                    }
                }
            }
            if (mcpChanged) McpServer.restart(context)
            Result(true, changed.joinToString(","), changed)
        } catch (error: Throwable) {
            Result(false, error.message ?: error.javaClass.simpleName, emptyList())
        }
    }
}
