package ru.uvw.byecensor

import ru.uvw.byecensor.logic.AppSettings
import ru.uvw.byecensor.logic.JournalExport
import ru.uvw.byecensor.logic.McpProtocol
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore

/**
 * Local MCP server of byecensor.
 *
 * Lives in the app process (not tied to the proxy service), listens on 127.0.0.1 only and asks
 * for the shared token in `Authorization: Bearer ...`. The port and token are written by
 * dshnc through ConfigActivity; dshnc discovers tools with `initialize` + `tools/list` and
 * receives `notifications/tools/list_changed` over the SSE stream.
 */
object McpServer {
    /** Human-readable contract version; increment the suffix when the tool contract changes. */
    private const val CONTRACT = "2026-12-25.2"
    private const val ACTION_READY = "ru.uvw.byecensor.MCP_READY"

    @Volatile private var server: ServerSocket? = null
    @Volatile private var runningPort = 0
    @Volatile private var runningToken = ""
    private val sseClients = CopyOnWriteArrayList<Socket>()
    private val activeSockets = CopyOnWriteArrayList<Socket>()
    private val clientSlots = Semaphore(32)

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
        notifyToolsChanged()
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
        for (client in activeSockets) runCatching { client.close() }
        activeSockets.clear()
    }

    /** Tell connected MCP clients that tools/list changed (after a config/tool change). */
    fun notifyToolsChanged() {
        val data = "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}\n\n"
        for (client in sseClients.toList()) {
            if (client.isClosed) {
                sseClients.remove(client)
                activeSockets.remove(client)
                continue
            }
            runCatching {
                client.getOutputStream().write(data.toByteArray(Charsets.UTF_8))
                client.getOutputStream().flush()
            }.onFailure {
                sseClients.remove(client)
                activeSockets.remove(client)
                runCatching { client.close() }
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket, context: Context, token: String) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            if (!clientSlots.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            activeSockets.add(client)
            Thread({
                val keepOpen = runCatching { handleClient(client, context, token) }.getOrDefault(false)
                if (!keepOpen) {
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
                clientSlots.release()
            }, "byecensor-mcp-client").apply { isDaemon = true }.start()
        }
    }

    /** @returns true when the socket stays open (SSE stream). */
    private fun handleClient(socket: Socket, context: Context, token: String): Boolean {
        socket.soTimeout = 8_000
        val input = socket.getInputStream()
        val out = socket.getOutputStream()
        val requestLine = readLine(input) ?: return false
        val parts = requestLine.split(' ')
        if (parts.size < 2) {
            respond(out, 400, "application/json", "{\"error\":\"bad request\"}")
            return false
        }
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: return false
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            if (headers.size > 100) {
                respond(out, 400, "application/json", "{\"error\":\"too many headers\"}")
                return false
            }
        }
        val host = headers["host"].orEmpty()
        if (!host.startsWith("127.0.0.1") && !host.startsWith("localhost")) {
            respond(out, 400, "application/json", "{\"error\":\"bad host\"}")
            return false
        }
        if (!McpProtocol.authorized(headers["authorization"], token)) {
            respond(out, 401, "application/json", "{\"error\":\"unauthorized\"}")
            return false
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
            return true
        }
        if (method == "POST" && path == "/mcp") {
            if (headers.containsKey("transfer-encoding")) {
                respond(out, 411, "application/json", "{\"error\":\"Content-Length required\"}")
                return false
            }
            val length = headers["content-length"]?.toIntOrNull() ?: -1
            if (length < 0 || length > 2_000_000) {
                respond(out, 413, "application/json", "{\"error\":\"too large or missing length\"}")
                return false
            }
            val body = String(readFully(input, length), Charsets.UTF_8)
            val answer = McpProtocol.handle(body, version(context), CONTRACT) { name, args ->
                callTool(context, name, args)
            }
            if (answer == null) {
                respond(out, 202, "application/json", "")
            } else {
                respond(out, 200, "application/json", answer.toString())
            }
            return false
        }
        respond(out, 404, "application/json", "{\"error\":\"not found\"}")
        return false
    }

    private fun callTool(context: Context, name: String, args: JSONObject): JSONObject {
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
                    folder = relative.substringBeforeLast('/', "")
                    fileName = relative.substringAfterLast('/')
                } else {
                    folder = args.optString("folder").trim().ifBlank { "ByeCensor" }
                    fileName = args.optString("name").trim().ifBlank { "byecensor-journal.txt" }
                }
                val written = JournalExport.write(context, folder, fileName, text)
                    ?: error(tr("не удалось записать файл журнала"))
                McpProtocol.ok(written, JSONObject()
                    .put("path", written)
                    .put("bytes", text.toByteArray().size))
            }
            "journal_read" -> {
                val onlyApp = args.optString("only") == "app"
                val all = if (onlyApp) ProxyService.State.own else ProxyService.State.lines
                val pattern = args.optString("pattern")
                val limit = args.optInt("limit", 200).coerceIn(1, 1000)
                if (pattern.length > 200) throw IllegalArgumentException(tr("pattern длиннее 200 символов"))
                val matched = if (pattern.isBlank()) {
                    all
                } else {
                    val regex = try {
                        Regex(pattern)
                    } catch (error: Throwable) {
                        throw IllegalArgumentException(tr("неверное регулярное выражение: {}", error.message ?: pattern))
                    }
                    all.filter { regex.containsMatchIn(it.take(2000)) }
                }
                val selected = matched.takeLast(limit)
                val text = selected.joinToString("\n")
                val structured = JSONObject()
                    .put("lines", selected.size)
                    .put("total", matched.size)
                McpProtocol.ok(text, structured)
            }
            "config_get" -> {
                val values = AppSettings.get(store)
                McpProtocol.ok(values.toString(), values)
            }
            "config_set" -> {
                val values = LinkedHashMap<String, Any?>()
                for (key in args.keys()) {
                    if (key !in AppSettings.KEYS) throw IllegalArgumentException(tr("неизвестный параметр: {}", key))
                    if (args.has(key) && !args.isNull(key)) values[key] = args.opt(key)
                }
                val applied = AppSettings.apply(store, values)
                if (applied.kernel.isNotEmpty()) {
                    store.configDirty = true
                    if (ProxyService.State.running) {
                        runCatching { ProxyService.reload(context, "MCP config_set ${applied.changed.joinToString(",")}") }
                    }
                }
                val structured = JSONObject().put("changed", JSONArray(applied.changed))
                McpProtocol.ok(if (applied.changed.isEmpty()) tr("изменений нет") else applied.changed.joinToString(","), structured)
            }
            "status" -> {
                val result = JSONObject()
                    .put("version", version(context))
                    .put("proxyRunning", ProxyService.State.running)
                    .put("proxyReady", ProxyService.State.ready)
                    .put("profile", store.selected()?.title() ?: JSONObject.NULL)
                    .put("mcpPort", store.mcpPort)
                McpProtocol.ok(result.toString(), result)
            }
            else -> throw IllegalArgumentException(tr("нет такого инструмента: {}", name))
        }
    }

    private fun version(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName ?: "unknown"
    }.getOrDefault("unknown")

    private fun respond(out: java.io.OutputStream, status: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            411 -> "Length Required"
            413 -> "Payload Too Large"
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
        if (buffer.size() >= 16_384) throw java.io.IOException("line too long")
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
