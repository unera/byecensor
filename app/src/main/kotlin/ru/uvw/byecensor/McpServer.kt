package ru.uvw.byecensor

import ru.uvw.byecensor.logic.AppSettings
import ru.uvw.byecensor.logic.JournalExport
import ru.uvw.byecensor.logic.tr
import ru.uvw.byecensor.store.Store

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Local MCP server of byecensor.
 *
 * Lives in the app process (not tied to the proxy service), listens on 127.0.0.1 only and asks
 * for the shared token in `Authorization: Bearer ...`. The port and token are written by
 * dshnc through ConfigActivity; dshnc discovers tools with `initialize` + `tools/list` and
 * receives `notifications/tools/list_changed` over the SSE stream.
 */
object McpServer {
    private const val PROTOCOL = "2024-11-05"
    /** Human-readable contract version; increment the suffix when the tool contract changes. */
    private const val CONTRACT = "2026-12-25.2"
    private const val ACTION_READY = "ru.uvw.byecensor.MCP_READY"

    @Volatile private var server: ServerSocket? = null
    @Volatile private var runningPort = 0
    @Volatile private var runningToken = ""
    private val sseClients = CopyOnWriteArrayList<Socket>()

    @Synchronized
    fun restart(context: Context) {
        stop()
        start(context)
    }

    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        val store = Store(app)
        val port = store.mcpPort
        val token = store.mcpToken
        if (port <= 0 || token.isEmpty()) return
        if (server != null && runningPort == port && runningToken == token) return
        stop()
        val socket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            }
        }.getOrElse {
            ProxyService.State.log(tr("MCP: порт {} не открылся: {}", port, it.message ?: it.javaClass.simpleName))
            return
        }
        server = socket
        runningPort = port
        runningToken = token
        Thread({ acceptLoop(socket, app, token) }, "byecensor-mcp").apply { isDaemon = true }.start()
        ProxyService.State.log(tr("MCP: слушаю 127.0.0.1:{}", port))
        val callback = store.mcpCallbackPackage
        if (callback.isNotBlank()) {
            runCatching {
                app.sendBroadcast(
                    Intent(ACTION_READY)
                        .setPackage(callback)
                        .putExtra("port", port),
                )
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        runningPort = 0
        runningToken = ""
        for (client in sseClients) runCatching { client.close() }
        sseClients.clear()
    }

    /** Tell connected MCP clients that tools/list changed (after a config/tool change). */
    fun notifyToolsChanged() {
        val data = "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}\n\n"
        for (client in sseClients) {
            runCatching {
                client.getOutputStream().write(data.toByteArray(Charsets.UTF_8))
                client.getOutputStream().flush()
            }.onFailure {
                sseClients.remove(client)
                runCatching { client.close() }
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket, context: Context, token: String) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            Thread({ handleClient(client, context, token) }, "byecensor-mcp-client").apply { isDaemon = true }.start()
        }
    }

    private fun handleClient(socket: Socket, context: Context, token: String) {
        var keepOpen = false
        try {
            socket.soTimeout = 8_000
            val input = socket.getInputStream()
            val out = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty().substringBefore('?')
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                if (headers.size > 100) break
            }
            val expected = "Bearer $token"
            val auth = headers["authorization"].orEmpty()
            if (token.isEmpty() || !MessageDigest.isEqual(auth.toByteArray(), expected.toByteArray())) {
                respond(out, 401, "application/json", "{\"error\":\"unauthorized\"}")
                return
            }
            if (method == "GET" && path == "/mcp/events") {
                val head = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/event-stream\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "Connection: keep-alive\r\n\r\n"
                out.write(head.toByteArray(Charsets.UTF_8))
                out.write(": connected\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
                sseClients.add(socket)
                keepOpen = true
                return
            }
            if (method == "POST" && path == "/mcp") {
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                if (length < 0 || length > 2_000_000) {
                    respond(out, 413, "application/json", "{\"error\":\"too large\"}")
                    return
                }
                val body = String(readFully(input, length), Charsets.UTF_8)
                val answer = handleRpc(context, body)
                if (answer == null) {
                    respond(out, 202, "application/json", "")
                } else {
                    respond(out, 200, "application/json", answer.toString())
                }
                return
            }
            respond(out, 404, "application/json", "{\"error\":\"not found\"}")
        } catch (_: Throwable) {
            // a broken client is not a reason to disturb anything: just close it
        } finally {
            if (!keepOpen) runCatching { socket.close() }
        }
    }

    /** One JSON-RPC request; null means it was a notification and needs no response body. */
    private fun handleRpc(context: Context, body: String): JSONObject? {
        val request = runCatching { JSONObject(body) }.getOrNull()
            ?: return rpcError(JSONObject.NULL, -32700, tr("неверный JSON"))
        val method = request.optString("method")
        val hasId = request.has("id")
        val id: Any = if (hasId) request.opt("id") else JSONObject.NULL
        if (!hasId) {
            // notifications/initialized and friends: accepted without a reply
            return null
        }
        val params = request.optJSONObject("params") ?: JSONObject()
        return try {
            val result: JSONObject = when (method) {
                "initialize" -> JSONObject()
                    .put("protocolVersion", PROTOCOL)
                    .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", true)))
                    .put("serverInfo", JSONObject()
                        .put("name", "byecensor")
                        .put("version", version(context))
                        .put("contract", CONTRACT))
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", tools())
                "tools/call" -> toolResult(callTool(context, params))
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

    private fun tools(): JSONArray {
        fun prop(type: String, description: String = "") =
            JSONObject().put("type", type).also { if (description.isNotBlank()) it.put("description", description) }
        val saveArgs = JSONObject()
            .put("path", prop("string", "Абсолютный путь под /storage/emulated/0/Download/"))
            .put("folder", prop("string", "Папка внутри Download, если path не задан"))
            .put("name", prop("string", "Имя файла, если path не задан"))
            .put("only", JSONObject().put("type", "string").put("enum", JSONArray().put("all").put("app"))
                .put("description", "app — без построчных строк трафика"))
        val setArgs = JSONObject()
            .put("subscription", prop("string", "URL подписки"))
            .put("speedUrl", prop("string", "URL теста скорости"))
            .put("byedpiArgs", prop("string", "Аргументы ByeDPI"))
            .put("byedpiEnabled", prop("boolean"))
            .put("muxEnabled", prop("boolean"))
            .put("viaServer", prop("boolean"))
            .put("port", prop("integer", "Локальный SOCKS-порт"))
            .put("httpPort", prop("integer", "Локальный HTTP-порт, 0 — выключить"))
        val readArgs = JSONObject()
            .put("pattern", prop("string", "Регулярное выражение для строк журнала; пусто — все строки"))
            .put("only", JSONObject().put("type", "string").put("enum", JSONArray().put("all").put("app"))
                .put("description", "app — без построчных строк трафика"))
            .put("limit", prop("integer", "Сколько последних строк вернуть (1..1000, по умолчанию 200)"))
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

    private fun callTool(context: Context, params: JSONObject): JSONObject {
        val name = params.optString("name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        val store = Store(context)
        return when (name) {
            "journal_export" -> {
                val onlyApp = args.optString("only") == "app"
                val text = JournalExport.text(onlyApp)
                val folder: String
                val fileName: String
                val path = args.optString("path").trim()
                val prefix = "/storage/emulated/0/Download/"
                if (path.startsWith(prefix) && path.length > prefix.length) {
                    val relative = path.removePrefix(prefix)
                    val dir = relative.substringBeforeLast('/', "")
                    folder = dir
                    fileName = relative.substringAfterLast('/')
                } else {
                    folder = args.optString("folder").trim().ifBlank { "ByeCensor" }
                    fileName = args.optString("name").trim().ifBlank { "byecensor-journal.txt" }
                }
                val written = JournalExport.write(context, folder, fileName, text)
                    ?: error(tr("не удалось записать файл журнала"))
                ok(written, JSONObject()
                    .put("path", written)
                    .put("bytes", text.toByteArray().size))
            }
            "journal_read" -> {
                val onlyApp = args.optString("only") == "app"
                val all = if (onlyApp) ProxyService.State.own else ProxyService.State.lines
                val pattern = args.optString("pattern")
                val limit = args.optInt("limit", 200).coerceIn(1, 1000)
                val matched = if (pattern.isBlank()) {
                    all
                } else {
                    val regex = try {
                        Regex(pattern)
                    } catch (error: Throwable) {
                        throw IllegalArgumentException(tr("неверное регулярное выражение: {}", error.message ?: pattern))
                    }
                    all.filter { regex.containsMatchIn(it) }
                }
                val selected = matched.takeLast(limit)
                val text = selected.joinToString("\n")
                val structured = JSONObject()
                    .put("lines", selected.size)
                    .put("total", matched.size)
                ok(text, structured)
            }
            "config_get" -> {
                val values = AppSettings.get(store)
                ok(values.toString(), values)
            }
            "config_set" -> {
                val values = LinkedHashMap<String, Any?>()
                for (key in AppSettings.KEYS) if (args.has(key)) values[key] = args.opt(key)
                val applied = AppSettings.apply(store, values)
                if (applied.kernel.isNotEmpty()) {
                    store.configDirty = true
                    if (ProxyService.State.running) {
                        runCatching { ProxyService.reload(context, "MCP config_set ${applied.changed.joinToString(",")}") }
                    }
                }
                val structured = JSONObject().put("changed", JSONArray(applied.changed))
                ok(if (applied.changed.isEmpty()) tr("изменений нет") else applied.changed.joinToString(","), structured)
            }
            "status" -> {
                val result = JSONObject()
                    .put("version", version(context))
                    .put("proxyRunning", ProxyService.State.running)
                    .put("proxyReady", ProxyService.State.ready)
                    .put("profile", store.selected()?.title() ?: JSONObject.NULL)
                    .put("mcpPort", store.mcpPort)
                ok(result.toString(), result)
            }
            else -> error(tr("нет такого инструмента: {}", name))
        }
    }

    private fun ok(text: String, structured: JSONObject? = null): JSONObject {
        val result = JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .put("isError", false)
        if (structured != null) result.put("structuredContent", structured)
        return result
    }

    private fun toolResult(result: JSONObject): JSONObject = result

    private fun version(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName ?: "unknown"
    }.getOrDefault("unknown")

    private fun respond(out: java.io.OutputStream, status: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            202 -> "Accepted"
            401 -> "Unauthorized"
            413 -> "Payload Too Large"
            404 -> "Not Found"
            else -> "Error"
        }
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: $type; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buffer = java.io.ByteArrayOutputStream()
        while (buffer.size() < 16_384) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buffer.write(b)
        }
        return buffer.toString("UTF-8")
    }

    private fun readFully(input: InputStream, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(bytes, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return if (offset == length) bytes else bytes.copyOf(offset)
    }
}
