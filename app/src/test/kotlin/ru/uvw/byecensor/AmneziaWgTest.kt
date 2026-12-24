package ru.uvw.byecensor

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.AmneziaWg
import ru.uvw.byecensor.logic.Server
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater

/**
 * AmneziaWG profiles: the `.conf` text, the native `vpn://` link (qCompress of a JSON container)
 * and the SOCKS-carrying client config the app builds from them.
 */
class AmneziaWgTest {
    private val conf = """
        [Interface]
        PrivateKey = SFtJqdjW2bZpJZOzN3Cvhv2dwOa2yUfKkvFoG5OHp1M=
        Address = 10.66.66.2/32
        DNS = 1.1.1.1
        MTU = 1420
        Jc = 4
        Jmin = 40
        Jmax = 900
        S1 = 45
        S2 = 92
        H1 = 770641753
        H2 = 1086093868
        H3 = 1676571697
        H4 = 2451639225
        I1 = <b 0x0102>

        [Peer]
        PublicKey = zvK3r0+tMc0hH3lDG6awR2Q1dRvAx+kiZTVIUrohi0w=
        Endpoint = 82.147.89.168:443
        AllowedIPs = 0.0.0.0/0
        PersistentKeepalive = 15
    """.trimIndent()

    private fun clientConfig(server: Server): JSONObject =
        AmneziaWg.clientConfig(server, 1599, "byecensor", "pw")

    @Test
    fun `a conf becomes an amneziawg server`() {
        val server = Server.parse(conf)
        assertNotNull(server)
        server!!
        assertEquals(Server.AMNEZIAWG, server.protocol)
        assertEquals("82.147.89.168", server.host)
        assertEquals(443, server.port)
        assertEquals("udp", server.transport)
        assertEquals(conf, server.link().trim())
    }

    @Test
    fun `the client config carries the tunnel and the socks door`() {
        val server = Server.parse(conf)!!
        val json = clientConfig(server)
        assertEquals("127.0.0.1:1599", json.getString("listen"))
        assertEquals("byecensor", json.getString("user"))
        assertEquals("pw", json.getString("password"))
        assertEquals("82.147.89.168:443", json.getString("endpoint"))
        assertEquals(4, json.getInt("jc"))
        assertEquals(45, json.getInt("s1"))
        assertEquals(92, json.getInt("s2"))
        assertEquals(1086093868L, json.getLong("h2"))
        assertEquals("<b 0x0102>", json.getString("i1"))
        assertEquals(15, json.getInt("keepalive"))
        assertEquals("[\"10.66.66.2/32\"]", json.getJSONArray("addresses").toString())
        assertEquals("[\"1.1.1.1\"]", json.getJSONArray("dns").toString())
        assertEquals("[\"0.0.0.0/0\"]", json.getJSONArray("allowed_ips").toString())
        // private key and peer key are base64 in the conf and hex in the UAPI the client speaks
        assertEquals(64, json.getString("private_key").length)
        assertEquals(64, json.getString("peer_public_key").length)
    }

    @Test
    fun `xray dials the loopback door, not the server itself`() {
        val server = Server.parse(conf)!!
        assertTrue(runCatching { server.outbound() }.isFailure)
    }

    /** Qt qCompress: 4-byte big-endian length, then zlib. */
    private fun qCompress(text: String): String {
        val raw = text.toByteArray(Charsets.UTF_8)
        val def = Deflater(Deflater.BEST_COMPRESSION)
        def.setInput(raw)
        def.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!def.finished()) {
            val n = def.deflate(buf)
            out.write(buf, 0, n)
        }
        def.end()
        val all = ByteArrayOutputStream()
        all.write(
            byteArrayOf(
                (raw.size ushr 24).toByte(), (raw.size ushr 16).toByte(),
                (raw.size ushr 8).toByte(), raw.size.toByte(),
            ),
        )
        all.write(out.toByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(all.toByteArray())
    }

    @Test
    fun `a vpn link is a qCompressed json container with the conf inside`() {
        val lastConfig = JSONObject().put("config", conf).put("hostName", "82.147.89.168").toString()
        val container = JSONObject()
            .put("container", "amnezia-awg")
            .put("awg", JSONObject().put("last_config", lastConfig))
        val root = JSONObject()
            .put("description", "xa")
            .put("defaultContainer", "amnezia-awg")
            .put("containers", JSONArray().put(container))
        val link = "vpn://" + qCompress(root.toString())
        val imported = AmneziaWg.decodeVpnLink(link)
        assertNotNull(imported)
        assertEquals("xa", imported!!.name)
        assertTrue(imported.conf.contains("[Interface]"))
        val server = Server.parse(link)
        assertNotNull(server)
        assertEquals(Server.AMNEZIAWG, server!!.protocol)
        assertEquals("xa", server.name)
        assertEquals("82.147.89.168", server.host)
        assertEquals(443, server.port)
    }

    @Test
    fun `amneziawg scheme links carry base64 conf or the uri-shaped form`() {
        val b64 = "amneziawg://" + Base64.getUrlEncoder().encodeToString(conf.toByteArray()) + "#m"
        val fromB64 = Server.parse(b64)
        assertNotNull(fromB64)
        assertEquals(Server.AMNEZIAWG, fromB64!!.protocol)
        assertEquals("m", fromB64.name)

        val urlSafe = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(conf.toByteArray()) + "#amnezia+data"
        val fromData = Server.parse("amnezia+data://$urlSafe")
        assertNotNull(fromData)
        assertEquals(Server.AMNEZIAWG, fromData!!.protocol)
        assertEquals("amnezia+data", fromData.name)
        assertEquals("82.147.89.168", fromData.host)
        assertEquals(443, fromData.port)
        assertEquals(conf, fromData.link().trim())

        val uri = "amneziawg://" +
            java.net.URLEncoder.encode("SFtJqdjW2bZpJZOzN3Cvhv2dwOa2yUfKkvFoG5OHp1M=", "UTF-8") +
            "@82.147.89.168:443?publickey=" +
            java.net.URLEncoder.encode("zvK3r0+tMc0hH3lDG6awR2Q1dRvAx+kiZTVIUrohi0w=", "UTF-8") +
            "&address=10.66.66.2%2F32&jc=4&s1=45&h1=770641753&i1=%3Cb%200x0102%3E#uri"
        val fromUri = Server.parse(uri)
        assertNotNull(fromUri)
        assertEquals(Server.AMNEZIAWG, fromUri!!.protocol)
        assertEquals("82.147.89.168", fromUri.host)
        assertEquals(443, fromUri.port)
        assertEquals("uri", fromUri.name)
        val json = clientConfig(fromUri)
        assertEquals("82.147.89.168:443", json.getString("endpoint"))
        assertEquals(45, json.getInt("s1"))
        assertEquals("<b 0x0102>", json.getString("i1"))
    }

    @Test
    fun `a plus in a query key survives and a conf without Address is rejected`() {
        val pub = "zvK3r0+tMc0hH3lDG6awR2Q1dRvAx+kiZTVIUrohi0w="
        val priv = "SFtJqdjW2bZpJZOzN3Cvhv2dwOa2yUfKkvFoG5OHp1M="
        val uri = "amneziawg://" + priv + "@82.147.89.168:443?publickey=" + pub +
            "&address=10.66.66.2%2F32#plus"
        val fromUri = Server.parse(uri)
        assertNotNull(fromUri)
        val json = clientConfig(fromUri!!)
        assertEquals(64, json.getString("peer_public_key").length)
        assertEquals(64, json.getString("private_key").length)

        val noAddr = conf.replace(Regex("(?m)^Address = .*$"), "")
        assertEquals(null, Server.parse(noAddr))

        val noDns = conf.replace(Regex("(?m)^DNS = .*$"), "")
        val serverNoDns = Server.parse(noDns)
        assertNotNull(serverNoDns)
        val jsonNoDns = clientConfig(serverNoDns!!)
        assertTrue(jsonNoDns.getJSONArray("dns").length() > 0)
    }
}
