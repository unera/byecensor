package ru.uvw.byecensor

import android.content.Context
import ru.uvw.byecensor.store.Store
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The journal over a local socket, for a tool on the same phone.
 *
 * The file in Downloads works but leaves a folder and a file on storage that has nothing to do with
 * the person's own things. A door on loopback leaves nothing at all: it exists while the proxy
 * runs, answers one question, and is invisible to everything that is not on this phone.
 *
 * Loopback alone is not a lock — every app on the phone can reach it — so the door asks for a
 * token. The token is minted once per installation and shown on the journal screen, where it can
 * be copied and handed to whatever reads the log.
 *
 * One request at a time, no keep-alive, no directory listing: this is a diagnostic tap, not a web
 * server.
 */
object JournalServer {
    /** Where the door listens. Loopback only, next to the proxy's own ports. */
    const val PORT = 11099

    private var server: ServerSocket? = null
    private var thread: Thread? = null
    private val recent = CopyOnWriteArrayList<String>()

    fun start(context: Context) {
        if (server != null) return
        val token = Store(context).journalToken
        val socket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT))
            }
        }.getOrElse {
            ProxyService.State.log("ошибка: локальный журнал не слушает порт $PORT (${it.message})")
            return
        }
        server = socket
        ProxyService.State.log("журнал доступен на 127.0.0.1:$PORT?token=…")
        thread = Thread {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                Thread { answer(client, token) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }
        thread?.start()
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        thread = null
    }

    /** A one-line request: the path and query, nothing else. */
    private fun answer(client: Socket, token: String) {
        runCatching {
            client.soTimeout = 4_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val request = reader.readLine().orEmpty()
            val path = request.split(' ').getOrNull(1).orEmpty()
            val given = path.substringAfter("token=", "").substringBefore('&')
            val allowed = path.startsWith("/journal") && given == token
            val body = if (allowed) {
                ProxyService.State.lines.joinToString("\n")
            } else {
                "Bye, Censor!: GET /journal?token=<токен из настроек → журнал>\n"
            }
            val head = buildString {
                append(if (allowed) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 403 Forbidden\r\n")
                append("Content-Type: text/plain; charset=utf-8\r\n")
                append("Content-Length: ").append(body.toByteArray().size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }
            client.getOutputStream().let {
                it.write(head.toByteArray())
                it.write(body.toByteArray())
                it.flush()
            }
        }
        runCatching { client.close() }
    }
}
