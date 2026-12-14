package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Server

/**
 * mieru profiles: imported, kept whole, and handed to the local client instead of to the kernel.
 *
 * A mieru profile is the one upstream this app does not dial itself — xray dials a SOCKS door on
 * loopback that the mieru client serves — so both halves are checked here: what the paste turns
 * into, and what the kernel is told about it.
 */
class MieruTest {
    private val vless = Server(
        id = "1", name = "Узел", protocol = "vless",
        host = "example.com", port = 443, secret = "uuid", security = "tls",
    )

    private val profile = """
        {
          "profileName": "берлин",
          "user": { "name": "u1", "password": "p1" },
          "servers": [
            {
              "ipAddress": "1.2.3.4",
              "portBindings": [
                { "portRange": "2012-2022", "protocol": "TCP" },
                { "port": 2027, "protocol": "UDP" }
              ]
            }
          ],
          "mtu": 1400,
          "multiplexing": { "level": "MULTIPLEXING_HIGH" }
        }
    """.trimIndent()

    @Test
    fun `a profile json becomes a mieru server`() {
        val servers = Server.parseJson(profile)
        assertEquals(1, servers.size)
        val mieru = servers.single()
        assertEquals(Server.MIERU, mieru.protocol)
        assertEquals("берлин", mieru.name)
        assertEquals("1.2.3.4", mieru.host)
        // the range is left to the client, the profile keeps it: a screen field would lose it
        assertEquals(2027, mieru.port)
        assertEquals("u1", mieru.user)
        assertEquals("p1", mieru.secret)
        assertEquals("udp", mieru.transport)
        assertTrue(mieru.raw.contains("MULTIPLEXING_HIGH"))
    }

    @Test
    fun `a whole client config yields every profile in it`() {
        val config = """
            {
              "profiles": [
                ${profile},
                {
                  "profileName": "второй",
                  "user": { "name": "u2", "password": "p2" },
                  "servers": [ { "ipAddress": "5.6.7.8",
                    "portBindings": [ { "port": 3333, "protocol": "TCP" } ] } ]
                }
              ],
              "activeProfile": "берлин",
              "rpcPort": 8964,
              "socks5Port": 1080
            }
        """.trimIndent()
        val servers = Server.parseJson(config)
        assertEquals(2, servers.size)
        assertEquals("берлин", servers[0].name)
        assertEquals("второй", servers[1].name)
        assertEquals(3333, servers[1].port)
    }

    @Test
    fun `the editor shows the profile and takes it back unchanged`() {
        val mieru = Server.parseJson(profile).single()
        // the edit field holds the profile itself: there is no share link in the vless family
        assertTrue(mieru.link().contains("\"profileName\""))
        val again = Server.parse(mieru.link())
        assertNotNull(again)
        assertEquals(mieru, again)
    }

    @Test
    fun `the kernel is pointed at the client instead of at a server`() {
        val mieru = Server.parseJson(profile).single()
        val config = Config.build(
            mieru, 1099, "u", "p", viaServer = true, uplinkPort = 1299,
        )
        val outbound = config.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("proxy", outbound.getString("tag"))
        assertEquals("socks", outbound.getString("protocol"))
        val door = outbound.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("127.0.0.1", door.getString("address"))
        assertEquals(1299, door.getInt("port"))
        // the tag is the one the routing rules already use, so the domain lists, the WhatsApp
        // doors and the counters keep working without knowing that the uplink changed
        val listed = Config.build(
            mieru, 1099, "u", "p",
            directDomains = listOf("ru"), viaServer = true, uplinkPort = 1299,
        ).getJSONObject("routing").getJSONArray("rules").getJSONObject(0)
        assertEquals("direct", listed.getString("outboundTag"))
    }

    @Test
    fun `a mieru uplink without a local door is refused`() {
        val mieru = Server.parseJson(profile).single()
        val error = runCatching {
            Config.build(mieru, 1099, "u", "p", viaServer = true, uplinkPort = 0)
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `a profile without a user or a port is not guessed at`() {
        assertEquals(0, Server.parseJson("""{"profileName":"x","servers":[]}""").size)
        assertEquals(
            0,
            Server.parseJson(
                """{"profileName":"x","user":{"name":"u","password":"p"},"servers":[]}""",
            ).size,
        )
        assertEquals(0, Server.parseJson("не json").size)
    }

    @Test
    fun `tun mode adds an interface inbound and sends its dns through the server`() {
        val plain = Config.build(vless, 1099, "u", "p", viaServer = true)
        assertEquals(1, plain.getJSONArray("inbounds").length())

        val config = Config.build(vless, 1099, "u", "p", viaServer = true, tun = true)
        val inbounds = config.getJSONArray("inbounds")
        // the SOCKS door stays first: app settings point at it, tun mode does not move it
        assertEquals("socks", inbounds.getJSONObject(0).getString("protocol"))
        val tun = inbounds.getJSONObject(inbounds.length() - 1)
        assertEquals("tun", tun.getString("protocol"))
        assertEquals("tun", tun.getString("tag"))
        assertEquals(true, tun.getJSONObject("sniffing").getBoolean("enabled"))

        val rules = config.getJSONObject("routing").getJSONArray("rules")
        val dns = (0 until rules.length())
            .map { rules.getJSONObject(it) }
            .firstOrNull { it.optString("port") == "53" }
        assertNotNull(dns)
        // a resolver reached over TCP through the proxy: UDP:53 is the first thing a server blocks,
        // and a question answered directly would name every site the phone visited
        assertEquals("dns-out", dns!!.getString("outboundTag"))
        assertEquals(
            "dns",
            config.getJSONArray("outbounds").getJSONObject(3).getString("protocol"),
        )
        assertEquals(
            "https+local://1.1.1.1/dns-query",
            config.getJSONObject("dns").getJSONArray("servers").getString(0),
        )
    }
}
