package ru.uvw.byecensor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.SingBox

/**
 * Hysteria2 and TUIC: share links the other clients write, and the sing-box config the local
 * client is handed. Like mieru and naive, xray does not dial these servers — it dials the SOCKS
 * door of a client process this app starts — so both halves are checked: the paste and the door.
 */
class SingBoxTest {
    private val hysteria = "hysteria2://pass123@xh.example.com:443/?sni=xh.example.com#nsk"

    @Test
    fun `a hysteria2 link becomes a server`() {
        val server = Server.parse(hysteria)
        assertNotNull(server)
        server!!
        assertEquals(Server.HYSTERIA2, server.protocol)
        assertEquals("xh.example.com", server.host)
        assertEquals(443, server.port)
        assertEquals("pass123", server.secret)
        assertEquals("xh.example.com", server.sni)
        assertEquals("nsk", server.name)
        assertEquals("quic", server.transport)
    }

    @Test
    fun `hy2 is the same scheme`() {
        val server = Server.parse("hy2://pw@example.com:8443#x")
        assertNotNull(server)
        assertEquals(Server.HYSTERIA2, server!!.protocol)
        assertEquals(8443, server.port)
        assertEquals("pw", server.secret)
    }

    @Test
    fun `a tuic link keeps uuid and password apart`() {
        val uuid = "8fc52de7-acaa-458e-b8aa-83fa4876de0c"
        val server = Server.parse("tuic://$uuid:pass@xt.example.com:443?sni=xt.example.com#t")
        assertNotNull(server)
        server!!
        assertEquals(Server.TUIC, server.protocol)
        assertEquals("xt.example.com", server.host)
        assertEquals(443, server.port)
        assertEquals(uuid, server.user)
        assertEquals("pass", server.secret)
        assertEquals("xt.example.com", server.sni)
        assertEquals("t", server.name)
    }

    @Test
    fun `both links round-trip to the same server`() {
        for (link in listOf(hysteria, "tuic://8fc52de7-acaa-458e-b8aa-83fa4876de0c:p@xt.example.com:443?sni=xt.example.com#t")) {
            val first = Server.parse(link)!!
            val second = Server.parse(first.link())
            assertNotNull(second)
            assertEquals(first.copy(id = second!!.id), second)
        }
    }

    @Test
    fun `links without credentials are refused`() {
        assertNull(Server.parse("hysteria2://xh.example.com"))
        assertNull(Server.parse("tuic://only-uuid@xt.example.com:443"))
        assertNull(Server.parse("tuic://uuid:@xt.example.com:443"))
    }

    @Test
    fun `the sing-box config has the door and the outbound`() {
        val hy = Server.parse(hysteria)!!
        val hyConfig = SingBox.clientConfig(hy, 1499, "u1", "p1")
        val hyOut = hyConfig.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("hysteria2", hyOut.getString("type"))
        assertEquals("xh.example.com", hyOut.getString("server"))
        assertEquals(443, hyOut.getInt("server_port"))
        assertEquals("pass123", hyOut.getString("password"))
        assertEquals("xh.example.com", hyOut.getJSONObject("tls").getString("server_name"))
        assertEquals(true, hyOut.getJSONObject("tls").getBoolean("enabled"))

        val tu = Server.parse("tuic://8fc52de7-acaa-458e-b8aa-83fa4876de0c:pp@xt.example.com:443#t")!!
        val tuOut = SingBox.clientConfig(tu, 1499, "u1", "p1")
            .getJSONArray("outbounds").getJSONObject(0)
        assertEquals("tuic", tuOut.getString("type"))
        assertEquals("8fc52de7-acaa-458e-b8aa-83fa4876de0c", tuOut.getString("uuid"))
        assertEquals("pp", tuOut.getString("password"))
        // no sni in the link: the server name is the address itself
        assertEquals("xt.example.com", tuOut.getJSONObject("tls").getString("server_name"))

        val inbound = hyConfig.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("socks", inbound.getString("type"))
        assertEquals(Config.LISTEN, inbound.getString("listen"))
        assertEquals(1499, inbound.getInt("listen_port"))
        val user = inbound.getJSONArray("users").getJSONObject(0)
        assertEquals("u1", user.getString("username"))
        assertEquals("p1", user.getString("password"))
    }

    @Test
    fun `the network dns servers go into the config`() {
        val server = Server.parse(hysteria)!!
        val config = SingBox.clientConfig(
            server, 1499, "u1", "p1", listOf("10.3.148.1", "2a06:fc00::1"),
        )
        val out = config.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("dns-0", out.getString("domain_resolver"))
        val servers = config.getJSONObject("dns").getJSONArray("servers")
        assertEquals(2, servers.length())
        assertEquals("udp", servers.getJSONObject(0).getString("type"))
        assertEquals("dns-0", servers.getJSONObject(0).getString("tag"))
        assertEquals("10.3.148.1", servers.getJSONObject(0).getString("server"))
        assertEquals("dns-1", servers.getJSONObject(1).getString("tag"))
        assertEquals("2a06:fc00::1", servers.getJSONObject(1).getString("server"))
    }

    @Test
    fun `without network dns servers sing-box keeps its own default`() {
        val server = Server.parse(hysteria)!!
        val config = SingBox.clientConfig(server, 1499, "u1", "p1")
        assertTrue(config.optJSONObject("dns") == null)
        assertTrue(!config.getJSONArray("outbounds").getJSONObject(0).has("domain_resolver"))
    }

    @Test
    fun `a pre-resolved address is dialed as an ip and needs no dns`() {
        val server = Server.parse(hysteria)!!
        val config = SingBox.clientConfig(
            server, 1499, "u1", "p1", listOf("192.168.1.1"), "82.147.89.168",
        )
        val out = config.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("82.147.89.168", out.getString("server"))
        assertEquals("xh.example.com", out.getJSONObject("tls").getString("server_name"))
        assertNull(config.optJSONObject("dns"))
        assertTrue(!out.has("domain_resolver"))
    }

    @Test
    fun `xray dials the loopback door, not the server itself`() {
        val server = Server.parse(hysteria)!!
        assertTrue(runCatching { server.outbound() }.isFailure)
        val config = Config.build(
            server, 1099, "u", "p", viaServer = true, uplinkPort = 1499,
            directDomains2 = listOf("xh.example.com"),
        )
        var proxy: JSONObject? = null
        val outbounds = config.getJSONArray("outbounds")
        for (i in 0 until outbounds.length()) {
            val item = outbounds.getJSONObject(i)
            if (item.optString("tag") == "proxy") proxy = item
        }
        assertNotNull(proxy)
        assertEquals("socks", proxy!!.getString("protocol"))
        assertEquals(
            1499,
            proxy.getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getInt("port"),
        )
    }
}
