package ru.uvw.byecensor.logic

import org.json.JSONObject
import ru.uvw.byecensor.store.Store

/**
 * The small whitelist of settings another app may change through ConfigActivity or MCP.
 * Values arrive either as strings from intent extras or as JSON values from MCP arguments.
 */
object AppSettings {
    val KEYS = listOf(
        "subscription", "speedUrl", "byedpiArgs", "byedpiEnabled",
        "muxEnabled", "viaServer", "port", "httpPort",
    )

    private val KERNEL = setOf(
        "byedpiArgs", "byedpiEnabled", "muxEnabled", "viaServer", "port", "httpPort",
    )

    class Applied(val changed: List<String>, val kernel: List<String>)

    fun get(store: Store): JSONObject = JSONObject()
        .put("subscription", store.subscription)
        .put("speedUrl", store.speedUrl)
        .put("byedpiArgs", store.byedpiArgs)
        .put("byedpiEnabled", store.byedpiEnabled)
        .put("muxEnabled", store.muxEnabled)
        .put("viaServer", store.viaServer)
        .put("port", store.port)
        .put("httpPort", store.httpPort)

    fun apply(store: Store, values: Map<String, Any?>): Applied {
        val changed = mutableListOf<String>()
        val kernel = mutableListOf<String>()
        for (key in KEYS) {
            if (!values.containsKey(key)) continue
            val value = values[key] ?: continue
            when (key) {
                "subscription" -> {
                    val url = value.toString().trim()
                    if (url.isBlank()) continue
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        throw IllegalArgumentException(tr("адрес подписки должен начинаться с http:// или https://"))
                    }
                    store.subscription = url
                    changed += key
                }
                "speedUrl" -> {
                    val url = value.toString().trim()
                    if (url.isBlank()) continue
                    if (!url.startsWith("http")) throw IllegalArgumentException(tr("нужен адрес вида https://…"))
                    store.speedUrl = url
                    changed += key
                }
                "byedpiArgs" -> {
                    val text = value.toString()
                    if (text.isBlank()) continue
                    store.byedpiArgs = text
                    changed += key
                }
                "byedpiEnabled", "muxEnabled", "viaServer" -> {
                    val on = bool(key, value)
                    when (key) {
                        "byedpiEnabled" -> store.byedpiEnabled = on
                        "muxEnabled" -> store.muxEnabled = on
                        "viaServer" -> store.viaServer = on
                    }
                    changed += key
                }
                "port" -> {
                    val port = integer(key, value)
                    if (port !in 1024..65535) throw IllegalArgumentException(tr("порт должен быть от 1024 до 65535"))
                    store.port = port
                    changed += key
                }
                "httpPort" -> {
                    val port = integer(key, value)
                    if (port != 0 && port !in 1024..65535) {
                        throw IllegalArgumentException(tr("httpPort: 0 или от 1024 до 65535"))
                    }
                    store.httpPort = port
                    changed += key
                }
            }
            if (key in KERNEL) kernel += key
        }
        return Applied(changed, kernel)
    }

    private fun bool(key: String, value: Any?): Boolean = when (value) {
        is Boolean -> value
        else -> when (value.toString().trim().lowercase()) {
            "1", "true", "yes", "on" -> true
            "0", "false", "no", "off" -> false
            else -> throw IllegalArgumentException(tr("{}: ожидается true/false, получено {}", key, value))
        }
    }

    private fun integer(key: String, value: Any?): Int = when (value) {
        is Number -> value.toInt()
        else -> value.toString().trim().toIntOrNull()
            ?: throw IllegalArgumentException(tr("{}: нужно число", key))
    }
}
