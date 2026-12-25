package ru.uvw.byecensor.logic

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Pure MCP/JSON-RPC logic of byecensor's local server.
 *
 * Kept free of Android and sockets so the protocol mapping can be covered by ordinary JVM tests:
 * authentication check, initialize, tools/list, tools/call and error shapes.
 */
object McpProtocol {
    const val PROTOCOL = "2024-11-05"

    fun authorized(header: String?, token: String): Boolean {
        if (token.isEmpty() || header == null) return false
        val expected = "Bearer $token"
        return MessageDigest.isEqual(header.toByteArray(), expected.toByteArray())
    }

    fun tools(): JSONArray {
        fun prop(type: String, description: String = "") =
            JSONObject().put("type", type).also { if (description.isNotBlank()) it.put("description", description) }
        val saveArgs = JSONObject()
            .put("path", prop("string", "Абсолютный путь под /storage/emulated/0/Download/"))
            .put("folder", prop("string", "Папка внутри Download, если path не задан"))
            .put("name", prop("string", "Имя файла, если path не задан"))
            .put("only", JSONObject().put("type", "string").put("enum", JSONArray().put("all").put("app"))
                .put("description", "app — без построчных строк трафика"))
        val readArgs = JSONObject()
            .put("pattern", prop("string", "Регулярное выражение для строк журнала; пусто — все строки"))
            .put("only", JSONObject().put("type", "string").put("enum", JSONArray().put("all").put("app"))
                .put("description", "app — без построчных строк трафика"))
            .put("limit", prop("integer", "Сколько последних строк вернуть (1..1000, по умолчанию 200)"))
        val setArgs = JSONObject()
            .put("subscription", prop("string", "URL подписки"))
            .put("speedUrl", prop("string", "URL теста скорости"))
            .put("byedpiArgs", prop("string", "Аргументы ByeDPI"))
            .put("byedpiEnabled", prop("boolean"))
            .put("muxEnabled", prop("boolean"))
            .put("viaServer", prop("boolean"))
            .put("port", prop("integer", "Локальный SOCKS-порт"))
            .put("httpPort", prop("integer", "Локальный HTTP-порт, 0 — выключить"))
        return JSONArray()
            .put(tool("journal_export", "Сохранить журнал byecensor в файл в Download и вернуть путь", saveArgs))
            .put(tool("journal_read", "Прочитать журнал byecensor прямо в ответе; можно отфильтровать pattern и limit", readArgs))
            .put(tool("config_get", "Текущие настройки byecensor", JSONObject()))
            .put(tool("config_set", "Изменить настройки byecensor", setArgs))
            .put(tool("status", "Состояние byecensor: версия, прокси, выбранный профиль, MCP-порт", JSONObject()))
    }

    private fun tool(name: String, description: String, properties: JSONObject): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put("inputSchema", JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("additionalProperties", false))

    fun ok(text: String, structured: JSONObject? = null): JSONObject {
        val result = JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .put("isError", false)
        if (structured != null) result.put("structuredContent", structured)
        return result
    }

    fun toolError(message: String): JSONObject = JSONObject()
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
        .put("isError", true)

    /**
     * One JSON-RPC request; null means it was a notification and needs no response body.
     * @param callTool executes a tool and returns its MCP result object; exceptions become
     *   isError=true results as MCP expects.
     */
    fun handle(
        body: String,
        serverVersion: String,
        contract: String,
        callTool: (String, JSONObject) -> JSONObject,
    ): JSONObject? {
        if (body.trimStart().startsWith("[")) {
            return rpcError(JSONObject.NULL, -32600, "batch-запросы не поддерживаются")
        }
        val request = runCatching { JSONObject(body) }.getOrNull()
            ?: return rpcError(JSONObject.NULL, -32700, "неверный JSON")
        val method = request.optString("method")
        val hasId = request.has("id")
        val id: Any = if (hasId) request.opt("id") else JSONObject.NULL
        if (!hasId) return null
        val params = request.optJSONObject("params") ?: JSONObject()
        return try {
            val result: JSONObject = when (method) {
                "initialize" -> JSONObject()
                    .put("protocolVersion", PROTOCOL)
                    .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", true)))
                    .put("serverInfo", JSONObject()
                        .put("name", "byecensor")
                        .put("version", serverVersion)
                        .put("contract", contract))
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", tools())
                "tools/call" -> {
                    val name = params.optString("name")
                    val rawArgs = if (params.has("arguments") && !params.isNull("arguments")) {
                        params.optJSONObject("arguments")
                            ?: return rpcError(id, -32602, "arguments должен быть объектом")
                    } else JSONObject()
                    try {
                        callTool(name, rawArgs)
                    } catch (error: Throwable) {
                        toolError(error.message ?: error.javaClass.simpleName)
                    }
                }
                else -> return rpcError(id, -32601, tr("метод не найден: {}", method))
            }
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)
        } catch (error: Throwable) {
            rpcError(id, -32603, error.message ?: error.javaClass.simpleName)
        }
    }

    private fun rpcError(id: Any, code: Int, message: String): JSONObject = JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", id)
        .put("error", JSONObject().put("code", code).put("message", message))
}
