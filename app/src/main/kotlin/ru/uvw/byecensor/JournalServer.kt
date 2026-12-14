package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.content.Context
import ru.uvw.byecensor.store.Store
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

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
    private var server: ServerSocket? = null
    private var thread: Thread? = null
    private var boundPort = 0

    /**
     * Open the door on [port], or leave it closed when the port is 0.
     *
     * Repeated calls are cheap and idempotent: the settings screen and the service both ask for the
     * door, and a port that is already serving the same number is left alone. Changing the number
     * closes the old door first — and waits for it, because a listening socket that is merely
     * `close()`d can still hold the port for a moment, which is where "Address already in use"
     * came from when the door was switched off and on again.
     */
    fun start(context: Context, port: Int) {
        if (port <= 0) {
            stop()
            return
        }
        if (server != null && boundPort == port) return
        stop()
        val token = Store(context).journalToken
        var lastError: Throwable? = null
        repeat(3) { attempt ->
            val socket = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
                }
            }.getOrElse {
                lastError = it
                Thread.sleep(200L * (attempt + 1))
                null
            } ?: return@repeat
            server = socket
            boundPort = port
            ProxyService.State.log(tr("журнал доступен на 127.0.0.1:{}?token=…", port))
            thread = Thread {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    Thread { answer(client, token) }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }
            thread?.start()
            return
        }
        boundPort = 0
        ProxyService.State.log(tr("ошибка: локальный журнал не слушает порт {} ({})", port, lastError?.message))
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        boundPort = 0
        // the accept thread wakes up on the closed socket; waiting for it means the descriptor is
        // really gone before the next bind asks for the same number
        runCatching { thread?.join(500) }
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
            // exact endpoint, and a comparison that does not leak the shared prefix by timing:
            // loopback is not a safe place, every app on the phone can knock on it
            val allowed = (path == "/journal" || path.startsWith("/journal?")) &&
                java.security.MessageDigest.isEqual(
                    given.toByteArray(), token.toByteArray(),
                )
            val appOnly = path.contains("only=app")
            val body = if (allowed) {
                (if (appOnly) ProxyService.State.own else ProxyService.State.lines)
                    .joinToString("\n")
            } else {
                tr("Bye, Censor!: GET /journal?token=<токен из настроек → журнал>\n")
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
