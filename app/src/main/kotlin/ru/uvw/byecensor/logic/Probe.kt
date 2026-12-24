package ru.uvw.byecensor.logic

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import javax.net.ssl.SSLSocketFactory

/**
 * The questions a person actually has when nothing works, asked in the order that separates
 * them: is the server reachable at all, does the local proxy accept my credentials, and does
 * traffic come out of the other end.
 *
 * Each probe answers with a sentence a human can act on, not with an exception class: "прокси не
 * принял логин или пароль" says more than `SocketTimeoutException`.
 */
object Probe {
    /** What came back: a short verdict, whether it counts as success, and latency when measured. */
    data class Result(val ok: Boolean, val text: String, val ms: Int? = null)

    /**
     * What the probe is doing right now.
     *
     * A check that never ends is useless without this: "зависло" tells nobody which of the five
     * blocking steps — SOCKS greeting, SOCKS reply, the TLS handshake, the request, the read —
     * never came back.
     */
    @Volatile
    var stage: String = ""
        private set

    /**
     * The network the phone is actually using right now.
     *
     * Without this a socket goes out through whatever the system considers default at that
     * instant; while the phone is waking its radio or switching between Wi-Fi and mobile data,
     * that choice can be a path that no longer exists, and the connect stalls until it times out
     * and only the second attempt succeeds.
     */
    @Volatile
    var network: android.net.Network? = null

    private fun at(stage: String) {
        this.stage = stage
    }

    /**
     * Read exactly what was asked for.
     *
     * A socket read may return fewer bytes than the buffer holds, and every leftover byte stays in
     * the stream: reading four reply bytes as "up to four" leaves the rest of the address to be
     * mistaken for TLS. That is how a perfectly good tunnel produced a BAD_DECRYPT handshake.
     */
    private fun readFully(input: java.io.InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var read = 0
        while (read < size) {
            val count = input.read(buffer, read, size - read)
            if (count < 0) throw Stage(tr("прокси закрыл соединение на середине ответа"))
            read += count
        }
        return buffer
    }

    /** A failure with the stage it happened at, so the answer can name it. */
    private class Stage(text: String) : IOException(text)

    /**
     * Reachability of the upstream: a plain TCP connect.
     *
     * This cannot prove the proxy will work — the server may reject the key — but it proves the
     * network path, which is the first thing to rule out.
     */
    /** Protocol whose client speaks UDP only: a TCP connect to its port says nothing about it. */
    fun udpOnly(protocol: String): Boolean =
        protocol == Server.AMNEZIAWG || protocol == Server.HYSTERIA2 || protocol == Server.TUIC

    fun server(server: Server, timeoutMs: Int = 3500, attempts: Int = 3): Result {
        // AmneziaWG, Hysteria2 and TUIC live on UDP only: a TCP connect proves nothing about them
        // (a direct port answers with ICMP port unreachable, and a shared :443 is some other
        // service's listener). They are checked through the tunnel instead — see uplink().
        if (udpOnly(server.protocol)) {
            return Result(false, tr("{}:{} — UDP-протокол: проверка только через туннель", server.host, server.port))
        }
        var last = ""
        repeat(attempts) { attempt ->
            val started = System.currentTimeMillis()
            val answer = try {
                Socket().use { socket ->
                    network?.let { runCatching { it.bindSocket(socket) } }
                    socket.connect(InetSocketAddress(server.host, server.port), timeoutMs)
                    val ms = (System.currentTimeMillis() - started).toInt()
                    Result(true, tr("{}:{} отвечает, {} мс", server.host, server.port, ms), ms)
                }
            } catch (error: IOException) {
                Result(false, tr("{}:{} не отвечает: {}", server.host, server.port, error.message ?: "нет связи"))
            }
            if (answer.ok) return answer
            last = answer.text
            // A single lost reply is worth one more try: on a phone the radio is asleep between
            // probes, and the first connection after an idle period pays for waking it up.
            if (attempt < attempts - 1) Thread.sleep(400)
        }
        return Result(false, last)
    }

    /**
     * The uplink question for a protocol whose port speaks UDP only: is the server actually
     * answering? A CONNECT through the local SOCKS door (a local client + xray already running)
     * pushes a packet to 1.1.1.1:443 the same way real traffic goes, so a success here means the
     * chosen server is alive and the tunnel to it works; a TCP connect to the port would only
     * measure some other listener.
     */
    fun uplink(server: Server, socksPort: Int, user: String, password: String, timeoutMs: Int = 8000): Result {
        val started = System.currentTimeMillis()
        val ping = ping(socksPort, user, password, timeoutMs = timeoutMs)
        val ms = System.currentTimeMillis() - started
        return if (ping.ok) {
            Result(true, tr("{}:{} отвечает через туннель, {} мс", server.host, server.port, ms), ms.toInt())
        } else {
            Result(false, tr("{}:{} через туннель не отвечает: {}", server.host, server.port, ping.text))
        }
    }

    /**
     * The whole chain through our own SOCKS, in plain HTTP.
     *
     * @returns the exit address, which is the one thing a person wants to see to believe it.
     */
    /**
     * Does anything answer on a local port?
     *
     * The cheapest honest question about the proxy: a socket that accepts a connection means the
     * kernel is alive, whatever the app's own flags say. Flags live in memory and survive neither
     * a killed process nor a service that was never started — a connect does not lie.
     */
    fun portOpen(port: Int, timeoutMs: Int = 400): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(Config.LISTEN, port), timeoutMs) }
        true
    } catch (error: IOException) {
        false
    } catch (error: SecurityException) {
        false
    }

    /**
     * The cheapest question there is: open a connection *through* the proxy and close it.
     *
     * The watchdog asks this every half a minute, and it does not need a page from ipify — it needs
     * to know whether the tunnel carries packets at all. A SOCKS CONNECT to a known address answers
     * exactly that: the greeting proves the local proxy takes our credentials, the reply proves the
     * far end is reachable and the tunnel is alive. Nothing is downloaded, so a slow target cannot
     * be mistaken for a dead tunnel.
     */
    fun ping(
        socksPort: Int,
        user: String,
        password: String,
        targetHost: String = "1.1.1.1",
        targetPort: Int = 443,
        timeoutMs: Int = 8000,
    ): Result = try {
        at(tr("проверка через прокси"))
        val started = System.currentTimeMillis()
        open(socksPort, user, password, targetHost, targetPort, timeoutMs).use {
            at(tr("ответ получен"))
            Result(true, tr("туннель отвечает"), (System.currentTimeMillis() - started).toInt())
        }
    } catch (broken: Throwable) {
        Result(false, broken.message ?: tr("туннель не ответил"))
    }

    fun socks(
        port: Int,
        user: String,
        password: String,
        targetHost: String = "api.ipify.org",
        timeoutMs: Int = 8000,
    ): Result = try {
        open(port, user, password, targetHost, 80, timeoutMs).use { socket ->
            val request = "GET / HTTP/1.1\r\nHost: $targetHost\r\nUser-Agent: byecensor\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            val answer = socket.getInputStream().bufferedReader().readText()
            val body = answer.substringAfter("\r\n\r\n", "").trim()
            if (body.isBlank()) Result(false, tr("прокси ответил, но тело пустое: {}", answer.take(80)))
            else Result(true, body.trim().take(46))
        }
    } catch (error: Stage) {
        Result(false, error.message ?: tr("прокси не пустил"))
    } catch (error: IOException) {
        Result(false, short(error))
    }

    /**
     * The same chain over HTTPS.
     *
     * `ifconfig.me` answers only over TLS, and an app that uses this proxy will use HTTP and
     * HTTPS both — so the test that matters is the one that ends in a TLS handshake. After the
     * SOCKS negotiation the socket is wrapped in TLS and the request goes through it.
     */
    /**
     * QUIC over the local proxy: SOCKS5 UDP ASSOCIATE, then a QUIC long-header packet carrying an
     * unsupported version to a public QUIC server. A real QUIC server answers such a packet with
     * Version Negotiation (version 0), which proves UDP/443 made it through the tunnel without
     * having to run a TLS 1.3 handshake here. Cloudflare 1.1.1.1 first, Google 8.8.8.8 second.
     */
    fun quic(port: Int, user: String, password: String, timeoutMs: Int = 5000): Result {
        at(tr("проверка QUIC (UDP/443)"))
        var control: Socket? = null
        return try {
            val socket = authenticated(port, user, password, timeoutMs)
            control = socket
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            // UDP ASSOCIATE, 0.0.0.0:0 — the relay tells us where its UDP port is
            out.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            out.flush()
            val head = readFully(input, 4)
            if (head[0].toInt() != 0x05) throw Stage(tr("это не SOCKS5: версия {}", head[0]))
            if (head[1].toInt() != 0x00) {
                throw Stage(tr("SOCKS не выдал UDP-порт (код {})", head[1].toInt() and 0xff))
            }
            val relayHost = when (head[3].toInt() and 0xff) {
                0x01 -> InetAddress.getByAddress(readFully(input, 4)).hostAddress ?: "127.0.0.1"
                0x03 -> String(readFully(input, readFully(input, 1)[0].toInt() and 0xff), Charsets.UTF_8)
                0x04 -> InetAddress.getByAddress(readFully(input, 16)).hostAddress ?: "::1"
                else -> throw Stage(tr("непонятный ответ SOCKS"))
            }
            val portBytes = readFully(input, 2)
            val relayPort = ((portBytes[0].toInt() and 0xff) shl 8) or (portBytes[1].toInt() and 0xff)
            val relay = if (relayHost == "0.0.0.0" || relayHost == "::") "127.0.0.1" else relayHost
            DatagramSocket().use { udp ->
                udp.soTimeout = timeoutMs
                var last = tr("нет ответа")
                for ((label, ip) in listOf(
                    "1.1.1.1" to byteArrayOf(1, 1, 1, 1),
                    "8.8.8.8" to byteArrayOf(8, 8, 8, 8),
                )) {
                    val dcid = ByteArray(8).also { SecureRandom().nextBytes(it) }
                    val scid = ByteArray(8).also { SecureRandom().nextBytes(it) }
                    val packet = ByteArray(1200)
                    packet[0] = 0xC0.toByte()
                    packet[1] = 0x0a; packet[2] = 0x0a; packet[3] = 0x0a; packet[4] = 0x0a // unsupported version
                    packet[5] = 8; dcid.copyInto(packet, 6)
                    packet[14] = 8; scid.copyInto(packet, 15)
                    // SOCKS UDP header: RSV(2) FRAG(1) ATYP(1) DST.ADDR DST.PORT, then the payload
                    val query = ByteArray(10 + packet.size)
                    query[3] = 0x01
                    ip.copyInto(query, 4)
                    query[8] = 0x01; query[9] = 0xbb.toByte() // port 443
                    packet.copyInto(query, 10)
                    val started = System.currentTimeMillis()
                    udp.send(DatagramPacket(query, query.size, InetSocketAddress(relay, relayPort)))
                    val buffer = ByteArray(2048)
                    val reply = DatagramPacket(buffer, buffer.size)
                    try {
                        udp.receive(reply)
                    } catch (timeout: java.net.SocketTimeoutException) {
                        last = tr("{} не ответил", label)
                        continue
                    }
                    val data = reply.data
                    var offset = 4
                    offset += when (data[3].toInt() and 0xff) {
                        1 -> 4
                        4 -> 16
                        3 -> 1 + (data[4].toInt() and 0xff)
                        else -> 0
                    }
                    offset += 2
                    val isVersionNegotiation = reply.length >= offset + 5 &&
                        (data[offset].toInt() and 0x80) != 0 &&
                        data[offset + 1].toInt() == 0 && data[offset + 2].toInt() == 0 &&
                        data[offset + 3].toInt() == 0 && data[offset + 4].toInt() == 0
                    if (isVersionNegotiation) {
                        return Result(
                            true,
                            tr("QUIC (UDP/443) работает: {} ответил за {} мс",
                                label, System.currentTimeMillis() - started),
                        )
                    }
                    last = tr("{} ответил не по-QUIC", label)
                }
                Result(false, tr("QUIC (UDP/443) не прошёл: {}", last))
            }
        } catch (error: Stage) {
            Result(false, error.message ?: tr("проверка QUIC сорвалась"))
        } catch (error: IOException) {
            Result(false, short(error))
        } catch (error: Throwable) {
            Result(false, tr("проверка QUIC сорвалась: {}", error.message ?: error.javaClass.simpleName))
        } finally {
            runCatching { control?.close() }
        }
    }

    /**
     * The proxy test, honest about which half is broken.
     *
     * A TLS failure through a working proxy almost always means the path mangles large records
     * (an MTU problem between the phone and the server), while small requests still get through.
     * Rather than reporting "не работает", try the plain-HTTP request as well and say which of the
     * two arrived: that difference is the diagnosis.
     */
    fun proxy(port: Int, user: String, password: String, timeoutMs: Int = 12_000): Result {
        val deadline = System.currentTimeMillis() + timeoutMs
        fun left(): Int = (deadline - System.currentTimeMillis()).toInt()
        at(tr("проверка через HTTPS"))
        var secure = socksHttps(port, user, password, timeoutMs = left().coerceAtLeast(200))
        if (!secure.ok && left() > 500) {
            // One more try: the tunnel, the DNS answer and the TLS session are warm after the
            // first attempt, and a remote that closes the connection before the handshake ends
            // (ifconfig.me does, ~3 s) is a race against latency rather than a broken proxy.
            at(tr("проверка через HTTPS ещё раз"))
            secure = socksHttps(port, user, password, timeoutMs = left().coerceAtLeast(200))
        }
        if (secure.ok) return secure
        if (left() <= 0) return Result(false, tr("timeout: {}", secure.text))
        at(tr("проверка через HTTP"))
        val plain = socks(port, user, password, timeoutMs = left().coerceAtLeast(200))
        return when {
            plain.ok -> Result(
                false,
                tr("HTTPS не проходит ({}), а HTTP проходит: {}. ", secure.text, plain.text) +
                    tr("Похоже на MTU канала до сервера"),
            )
            else -> Result(false, secure.text)
        }
    }


    /**
     * Does a WhatsApp door answer, and whose certificate comes back?
     *
     * The chat door presents our own self-signed certificate (that is what Meta's own proxy does),
     * the media door forwards straight to `whatsapp.net`, so the certificate there must be Meta's.
     * Telling those two apart is exactly what a "медиа недоступно" complaint needs: it separates
     * "the kernel is not listening" from "the traffic does not reach WhatsApp".
     */

    /** Trusts the certificate the chat door presents, which is ours and self-signed by design. */
    private fun ownCertificateFactory(): SSLSocketFactory {
        val trustAll = arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
        })
        val context = javax.net.ssl.SSLContext.getInstance("TLS")
        context.init(null, trustAll, java.security.SecureRandom())
        return context.socketFactory
    }

    fun whatsappPort(port: Int, expectOwnCertificate: Boolean, timeoutMs: Int = 4000): Result = try {
        val started = System.currentTimeMillis()
        at(tr("соединение с портом {}", port))
        val raw = java.net.Socket()
        raw.connect(java.net.InetSocketAddress("127.0.0.1", port), timeoutMs)
        raw.soTimeout = timeoutMs
        // The chat door presents OUR self-signed certificate — that is the design, the same one
        // Meta's proxy uses — so verifying it against the system roots would report a failure
        // where everything is in fact fine. The media door is a passthrough, and there the
        // certificate must come from Meta; a permissive context would hide exactly that.
        val factory = if (expectOwnCertificate) ownCertificateFactory() else SSLSocketFactory.getDefault() as SSLSocketFactory
        val serverName = if (expectOwnCertificate) "proxy.whatsapp.net" else "whatsapp.net"
        val tls = factory.createSocket(raw, serverName, port, true) as javax.net.ssl.SSLSocket
        try {
            at(tr("рукопожатие с портом {}", port))
            tls.startHandshake()
            val issuer = tls.session.peerCertificates.firstOrNull()
                ?.let { (it as? java.security.cert.X509Certificate)?.issuerDN?.name }
                .orEmpty()
            val own = issuer.contains("proxy.whatsapp.net")
            val ms = System.currentTimeMillis() - started
            when {
                expectOwnCertificate && !own -> Result(false, tr("не наш сертификат: {}", issuer))
                !expectOwnCertificate && own -> Result(false, tr("вернулся наш сертификат вместо whatsapp.net"))
                else -> Result(true, tr("{} мс", ms))
            }
        } finally {
            runCatching { tls.close() }
        }
    } catch (error: IOException) {
        Result(false, short(error))
    }

    fun socksHttps(
        port: Int,
        user: String,
        password: String,
        targetHost: String = "ifconfig.me",
        timeoutMs: Int = 12000,
    ): Result = try {
        val started = System.currentTimeMillis()
        val raw = open(port, user, password, targetHost, 443, timeoutMs)
        val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(raw, targetHost, 443, true) as javax.net.ssl.SSLSocket
        try {
            tls.startHandshake()
            val request = "GET /ip HTTP/1.1\r\nHost: $targetHost\r\nUser-Agent: byecensor\r\n" +
                "Accept: text/plain\r\nConnection: close\r\n\r\n"
            tls.outputStream.write(request.toByteArray(Charsets.UTF_8))
            tls.outputStream.flush()
            val answer = tls.inputStream.bufferedReader().readText()
            val status = answer.lineSequence().firstOrNull().orEmpty()
            val body = answer.substringAfter("\r\n\r\n", "").trim()
            val ms = System.currentTimeMillis() - started
            if (body.isBlank()) {
                Result(false, tr("TLS прошёл, но ответ пустой: {}", status))
            } else {
                // short on purpose: two lines of prose push the screen around, and the only two
                // things worth reading are where we came out and how long it took
                Result(true, tr("{} · {} мс", body.trim().take(46), ms))
            }
        } finally {
            runCatching { tls.close() }
        }
    } catch (error: Stage) {
        Result(false, error.message ?: tr("прокси не пустил"))
    } catch (error: IOException) {
        Result(false, short(error))
    }


    /**
     * How fast the tunnel actually is: pull a known URL through the local proxy and time it.
     *
     * The point is not a benchmark score but the answer to "is the tunnel alive and is it usable
     * right now", which no ping can give: a chain can answer handshakes and still crawl. The URL
     * comes from the settings, so an operator can point it at their own server; the default is a
     * neutral file with a fixed size.
     *
     * @returns megabytes per second, the time to the first byte, and how much actually arrived.
     */
    fun speed(
        url: String,
        port: Int,
        user: String,
        password: String,
        maxBytes: Long = 32L * 1024 * 1024,
        timeoutMs: Int = 20_000,
    ): Result {
        val uri = try {
            java.net.URI(url)
        } catch (error: Exception) {
            return Result(false, tr("не разобрал адрес: {}", error.message))
        }
        if (uri.scheme != "https" && uri.scheme != "http") return Result(false, tr("нужен http(s)-адрес"))
        val host = uri.host ?: return Result(false, tr("в адресе нет хоста"))
        val secure = uri.scheme == "https"
        val hostPort = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val path = (uri.rawPath?.ifBlank { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")

        var socket: Socket? = null
        return try {
            val started = System.currentTimeMillis()
            val raw = open(port, user, password, host, hostPort, timeoutMs)
            socket = if (secure) {
                (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, host, hostPort, true) as javax.net.ssl.SSLSocket
            } else {
                raw
            }
            (socket as? javax.net.ssl.SSLSocket)?.startHandshake()
            val request = "GET $path HTTP/1.1\r\nHost: $host\r\n" +
                "User-Agent: byecensor\r\nAccept: */*\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply { write(request.toByteArray()); flush() }

            val input = java.io.BufferedInputStream(socket.getInputStream(), 64 * 1024)
            // header first, then the body: the first byte of the body tells whether the tunnel is
            // warm at all, the rest is throughput
            val header = StringBuilder()
            while (!header.endsWith("\r\n\r\n")) {
                val byte = input.read()
                if (byte < 0) return Result(false, tr("сервер закрыл соединение до ответа"))
                header.append(byte.toChar())
                if (header.length > 16_384) return Result(false, tr("ответ без заголовков"))
            }
            val status = header.lineSequence().firstOrNull().orEmpty()
            if (!status.contains(" 200") && !status.contains(" 206")) {
                return Result(false, tr("сервер ответил: {}", status.take(60)))
            }
            val firstByteAt = System.currentTimeMillis()
            var total = 0L
            val buffer = ByteArray(64 * 1024)
            while (total < maxBytes) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
            }
            val elapsed = System.currentTimeMillis() - started
            if (total <= 0) {
                Result(false, tr("тело ответа пустое"))
            } else {
                val mb = total / (1024.0 * 1024.0)
                val seconds = (System.currentTimeMillis() - firstByteAt) / 1000.0
                val rate = if (seconds > 0) mb / seconds else mb
                val ttfb = firstByteAt - started
                Result(true, String.format(tr("%.1f МБ за %.1f с · %.2f МБ/с · первый байт %d мс"),
                    mb, elapsed / 1000.0, rate, ttfb))
            }
        } catch (error: IOException) {
            Result(false, short(error))
        } finally {
            runCatching { socket?.close() }
        }
    }

    /**
     * SOCKS5 with a password, then CONNECT to the target.
     *
     * Written by hand rather than through a library: the two things worth telling apart are "the
     * proxy refused my password" and "the proxy is fine, the upstream is not", and only the
     * handshake separates them.
     *
     * @returns a socket already connected to the target, positioned after the reply.
     */
    /** Connect to the local SOCKS door and pass its username/password greeting. */
    private fun authenticated(
        port: Int,
        user: String,
        password: String,
        timeoutMs: Int,
    ): Socket {
        at(tr("соединение с ядром"))
        val socket = Socket()
        socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
        socket.soTimeout = timeoutMs
        val out = socket.getOutputStream()
        val input = socket.getInputStream()

        // greeting: version 5, one method — username and password
        out.write(byteArrayOf(0x05, 0x01, 0x02))
        out.flush()
        val greeting = readFully(input, 2)
        if (greeting[0].toInt() != 0x05) {
            runCatching { socket.close() }
            throw Stage(tr("это не SOCKS5: версия {}", greeting[0]))
        }
        if (greeting[1].toInt() != 0x02) {
            runCatching { socket.close() }
            throw Stage(tr("прокси не принял вход с паролем"))
        }

        val userBytes = user.toByteArray(Charsets.UTF_8)
        val passBytes = password.toByteArray(Charsets.UTF_8)
        val auth = ByteArray(3 + userBytes.size + passBytes.size)
        auth[0] = 0x01
        auth[1] = userBytes.size.toByte()
        userBytes.copyInto(auth, 2)
        auth[2 + userBytes.size] = passBytes.size.toByte()
        passBytes.copyInto(auth, 3 + userBytes.size)
        out.write(auth)
        out.flush()
        val authAnswer = readFully(input, 2)
        if (authAnswer[1].toInt() != 0x00) {
            runCatching { socket.close() }
            throw Stage(tr("прокси не принял логин или пароль"))
        }
        return socket
    }

    private fun open(
        port: Int,
        user: String,
        password: String,
        host: String,
        hostPort: Int,
        timeoutMs: Int,
    ): Socket {
        val socket = authenticated(port, user, password, timeoutMs)
        val out = socket.getOutputStream()
        val input = socket.getInputStream()
        val hostBytes = host.toByteArray(Charsets.UTF_8)
        val connect = ByteArray(7 + hostBytes.size)
        connect[0] = 0x05
        connect[1] = 0x01
        connect[2] = 0x00
        connect[3] = 0x03
        connect[4] = hostBytes.size.toByte()
        hostBytes.copyInto(connect, 5)
        connect[5 + hostBytes.size] = (hostPort shr 8).toByte()
        connect[6 + hostBytes.size] = (hostPort and 0xff).toByte()
        out.write(connect)
        out.flush()
        val reply = readFully(input, 4)
        if (reply[1].toInt() != 0x00) {
            throw Stage(tr("прокси не выпустил наружу (код {}): похоже, не работает сервер", reply[1]))
        }
        // the rest of the reply is the bound address; read it to stay in sync with the stream
        when (reply[3].toInt()) {
            0x01 -> readFully(input, 4 + 2)
            0x04 -> readFully(input, 16 + 2)
            0x03 -> {
                val length = readFully(input, 1)[0].toInt()
                if (length > 0) readFully(input, length + 2)
            }
            else -> throw Stage(tr("прокси ответил не по протоколу SOCKS5"))
        }
        return socket
    }

    /**
     * One short sentence about a failure.
     *
     * A native TLS error is a page of OpenSSL internals; what a person needs is the class of the
     * problem, not the stack of the library that noticed it.
     */
    private fun short(error: Throwable): String {
        val text = error.message.orEmpty()
        val kind = error.javaClass.simpleName
        return when {
            text.contains("BAD_DECRYPT") || text.contains("BAD_RECORD_MAC") ->
                tr("ошибка TLS: поток через прокси повреждён")
            text.contains("timed out", true) || error is java.net.SocketTimeoutException ->
                tr("нет ответа от прокси")
            text.contains("refused", true) -> tr("прокси не слушает: приложение не запущено")
            text.contains("unreachable", true) || text.contains("unknown host", true) ->
                tr("нет сети")
            text.isBlank() -> tr("ошибка: {}", kind)
            else -> tr("ошибка: ") + text.lineSequence().first().take(60)
        }
    }

    /** A subscription URL: does it answer, and with how many links. */
    fun subscription(url: String, timeoutMs: Int = 15000): Result = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "byecensor/0.1")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) return@runCatching Result(false, tr("подписка ответила кодом {}", code))
            val body = connection.inputStream.bufferedReader().readText()
            val direct = Server.parseAll(body)
            val servers = if (direct.isNotEmpty()) direct else Server.parseAll(
                String(java.util.Base64.getMimeDecoder().decode(body.trim()), Charsets.UTF_8),
            )
            if (servers.isEmpty()) Result(false, tr("ответ получен, но ссылок в нём нет"))
            else Result(true, tr("в подписке {} серверов", servers.size))
        } finally {
            connection.disconnect()
        }
    }.getOrElse { error ->
        Result(false, tr("подписка не открылась: {}", error.message ?: "нет связи"))
    }
}
