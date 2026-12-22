package ru.uvw.byecensor.logic

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Trying ByeDPI strategies one by one — the same idea as ByeByeDPI's "proxy test".
 *
 * Each strategy is a fresh byedpi process on a loopback port of its own; every test site is asked
 * through it directly over SOCKS5 (no xray in between: here the question is which desync setup
 * gets through the provider's DPI, and xray would only add noise). A site counts only when the
 * TLS session came up and an HTTP answer came back with a sensible status — a desynced request
 * that the server rejects with 400 is a miss, not a pass.
 */
object ByedpiProbe {
    /** Sites typed in any of the ways a person writes a list of domains. */
    fun sites(raw: String): List<String> =
        raw.split(Regex("[\\s,;]+")).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Strategies, one per line; blank lines and lines starting with # are skipped. */
    fun strategies(raw: String): List<String> =
        raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    private fun readN(input: java.io.InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var read = 0
        while (read < size) {
            val count = input.read(buffer, read, size - read)
            if (count < 0) throw java.io.IOException("конец потока")
            read += count
        }
        return buffer
    }

    /**
     * One HTTPS request through a local SOCKS5 door: did the handshake and the request survive?
     *
     * The status line is what tells a real answer from a mangled request: a DPI block ends in a
     * reset or a timeout, and a corrupted request ends in 400, which is not a working strategy.
     */
    fun checkHttps(socksPort: Int, host: String, timeoutMs: Int = 5000): Boolean = try {
        Socket().use { raw ->
            raw.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            raw.soTimeout = timeoutMs
            val out = raw.getOutputStream()
            val input = raw.getInputStream()
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greeting = readN(input, 2)
            if (greeting[0].toInt() != 0x05 || greeting[1].toInt() != 0x00) return false
            val hostBytes = host.toByteArray(Charsets.UTF_8)
            val request = ByteArray(7 + hostBytes.size)
            request[0] = 0x05; request[1] = 0x01; request[2] = 0x00; request[3] = 0x03
            request[4] = hostBytes.size.toByte()
            hostBytes.copyInto(request, 5)
            request[5 + hostBytes.size] = 0x01
            request[6 + hostBytes.size] = 0xbb.toByte()
            out.write(request)
            out.flush()
            val reply = readN(input, 4)
            if (reply[0].toInt() != 0x05 || reply[1].toInt() != 0x00) return false
            val skip = when (reply[3].toInt() and 0xff) {
                0x01 -> 4
                0x04 -> 16
                0x03 -> readN(input, 1)[0].toInt() and 0xff
                else -> return false
            }
            readN(input, skip + 2)
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, 443, true) as SSLSocket
            tls.soTimeout = timeoutMs
            tls.use {
                it.startHandshake()
                it.outputStream.write(
                    ("GET / HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
                )
                it.outputStream.flush()
                val status = it.inputStream.bufferedReader().readLine() ?: return false
                val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: return false
                code in 200..399
            }
        }
    } catch (error: Throwable) {
        false
    }

    private fun freePort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun portOpen(port: Int, timeoutMs: Int = 300): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), timeoutMs) }
        true
    } catch (error: Throwable) {
        false
    }

    /** Run one strategy against all sites and return how many sites answered. */
    fun testStrategy(
        binary: File,
        strategy: String,
        sites: List<String>,
        timeoutMs: Int = 5000,
    ): Int {
        if (sites.isEmpty()) return 0
        val port = freePort()
        val builder = ProcessBuilder(listOf(binary.absolutePath) + Byedpi.arguments(port, strategy))
        builder.environment()["TZ"] = java.util.TimeZone.getDefault().id
        builder.redirectErrorStream(true)
        builder.redirectOutput(File("/dev/null"))
        val process = runCatching { builder.start() }.getOrNull() ?: return 0
        try {
            val deadline = System.currentTimeMillis() + 3000
            var open = false
            while (!open && System.currentTimeMillis() < deadline) {
                open = portOpen(port)
                if (!open) Thread.sleep(80)
            }
            if (!open) return 0
            return sites.count { host -> checkHttps(port, host, timeoutMs) }
        } finally {
            runCatching { process.destroy() }
            runCatching { process.waitFor(500, TimeUnit.MILLISECONDS) }
        }
    }
}
