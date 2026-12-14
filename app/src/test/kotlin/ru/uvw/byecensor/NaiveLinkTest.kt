package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Server

/**
 * NaiveProxy links: `naive+https://user:pass@host:port#name`, the shape the clients that embed
 * naive write. There is no official scheme — the issue asking for one is open — so the parser
 * takes what those clients produce and nothing more: a link without a password is refused, not
 * guessed at.
 */
class NaiveLinkTest {
    private val link = "naive+https://naive:ECgA6tr7GejsIaU3J108@naive.uvw.ru#nsk"

    @Test
    fun `a naive plus https link becomes a server`() {
        val server = Server.parse(link)
        assertNotNull(server)
        server!!
        assertEquals(Server.NAIVE, server.protocol)
        assertEquals("naive.uvw.ru", server.host)
        assertEquals(443, server.port)
        assertEquals("naive", server.user)
        assertEquals("ECgA6tr7GejsIaU3J108", server.secret)
        assertEquals("nsk", server.name)
        assertEquals("https", server.transport)
    }

    @Test
    fun `quic and a bare naive scheme are read too`() {
        val quic = Server.parse("naive+quic://u:p@example.com:8443#q")
        assertNotNull(quic)
        assertEquals("quic", quic!!.transport)
        assertEquals(8443, quic.port)

        val bare = Server.parse("naive://u:p@example.com")
        assertNotNull(bare)
        assertEquals("https", bare!!.transport)
        assertEquals(443, bare.port)
        assertEquals("example.com:443", bare.name)
    }

    @Test
    fun `the link round-trips to the same server`() {
        val first = Server.parse(link)!!
        val second = Server.parse(first.link())
        assertNotNull(second)
        assertEquals(first.copy(id = second!!.id), second)
    }

    @Test
    fun `a link without credentials is refused`() {
        assertNull(Server.parse("naive+https://naive.uvw.ru"))
        assertNull(Server.parse("naive+https://naive@naive.uvw.ru"))
        assertNull(Server.parse("naive+http://u:p@naive.uvw.ru"))
    }

    @Test
    fun `naive has no xray outbound and travels through a loopback socks door`() {
        val server = Server.parse(link)!!
        assertTrue(runCatching { server.outbound() }.isFailure)
        val config = Config.build(
            server, 1099, "u", "p", viaServer = true, uplinkPort = 1399,
            directDomains2 = listOf("naive.uvw.ru"),
        )
        val outbounds = config.getJSONArray("outbounds")
        var proxy: org.json.JSONObject? = null
        for (i in 0 until outbounds.length()) {
            val item = outbounds.getJSONObject(i)
            if (item.optString("tag") == "proxy") proxy = item
        }
        assertNotNull(proxy)
        assertEquals("socks", proxy!!.getString("protocol"))
        val port = proxy.getJSONObject("settings").getJSONArray("servers")
            .getJSONObject(0).getInt("port")
        assertEquals(1399, port)
    }
}
