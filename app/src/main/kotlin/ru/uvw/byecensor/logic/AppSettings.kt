package ru.uvw.byecensor.logic

import org.json.JSONObject
import ru.uvw.byecensor.store.Store

/**
 * The small whitelist of settings another app may change through ConfigActivity or MCP.
 * Values arrive either as strings from intent extras or as JSON values from MCP arguments.
 * Validation happens before anything is written, so a bad value never leaves a half-applied
 * configuration behind.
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

    /** Normalised, validated values that differ from [current]. */
    class Plan(val changes: Map<String, Any?>, val kernel: List<String>)

    fun plan(values: Map<String, Any?>, current: JSONObject): Plan {
        val changes = LinkedHashMap<String, Any?>()
        val kernel = mutableListOf<String>()
        for (key in KEYS) {
            if (!values.containsKey(key)) continue
            val value = values[key] ?: continue
            val normalised: Any = when (key) {
                "subscription" -> {
                    val url = value.toString().trim()
                    if (url.isBlank()) continue
                    val lower = url.lowercase()
                    if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                        throw IllegalArgumentException(tr("адрес подписки должен начинаться с http:// или https://"))
                    }
                    url
                }
                "speedUrl" -> {
                    val url = value.toString().trim()
                    if (url.isBlank()) continue
                    val lower = url.lowercase()
                    if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                        throw IllegalArgumentException(tr("нужен адрес вида https://…"))
                    }
                    url
                }
                "byedpiArgs" -> {
                    val text = value.toString()
                    if (text.isBlank()) continue
                    text
                }
                "byedpiEnabled", "muxEnabled", "viaServer" -> bool(key, value)
                "port" -> {
                    val port = integer(key, value)
                    if (port !in 1024..65535) throw IllegalArgumentException(tr("порт должен быть от 1024 до 65535"))
                    port
                }
                "httpPort" -> {
                    val port = integer(key, value)
                    if (port != 0 && port !in 1024..65535) {
                        throw IllegalArgumentException(tr("httpPort: 0 или от 1024 до 65535"))
                    }
                    port
                }
                else -> continue
            }
            if (current.opt(key) != normalised) {
                changes[key] = normalised
                if (key in KERNEL) kernel += key
            }
        }
        return Plan(changes, kernel)
    }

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
        val plan = plan(values, get(store))
        for ((key, value) in plan.changes) {
            when (key) {
                "subscription" -> store.subscription = value as String
                "speedUrl" -> store.speedUrl = value as String
                "byedpiArgs" -> store.byedpiArgs = value as String
                "byedpiEnabled" -> store.byedpiEnabled = value as Boolean
                "muxEnabled" -> store.muxEnabled = value as Boolean
                "viaServer" -> store.viaServer = value as Boolean
                "port" -> store.port = value as Int
                "httpPort" -> store.httpPort = value as Int
            }
        }
        return Applied(plan.changes.keys.toList(), plan.kernel)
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
