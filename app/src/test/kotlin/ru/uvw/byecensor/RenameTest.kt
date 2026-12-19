package ru.uvw.byecensor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Mieru
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.ServerList

/**
 * Renaming a server, and the one mistake mieru's own format invites.
 */
class RenameTest {
    private val profile = """
        {
          "profileName": "matrix",
          "user": { "name": "matrix", "password": "secret" },
          "servers": [ { "ipAddress": "82.147.89.168",
            "portBindings": [ { "port": 5432, "protocol": "TCP" } ] } ],
          "mtu": 1400
        }
    """.trimIndent()

    private val vless = Server(
        id = "1", name = "старое", protocol = "vless",
        host = "x.uvw.ru", port = 443, secret = "uuid", security = "tls",
    )

    @Test
    fun `renaming a mieru profile renames the profile as well`() {
        val server = Server.parseJson(profile).single()
        val renamed = server.renamed("matrix-домен")
        assertEquals("matrix-домен", renamed.name)
        // the profile is what the client is handed: its own name has to follow, or the app and the
        // client disagree about what this server is called
        assertTrue(renamed.raw.contains("\"profileName\":\"matrix-домен\""))
    }

    @Test
    fun `a name is not part of the server's identity`() {
        val server = Server.parseJson(profile).single()
        val renamed = server.renamed("другое имя")
        assertEquals(ServerList.signature(server), ServerList.signature(renamed))
    }

    @Test
    fun `renaming a link server keeps its id and its fields`() {
        val renamed = vless.renamed("новое")
        assertEquals("новое", renamed.name)
        assertEquals(vless.id, renamed.id)
        assertEquals(vless.host, renamed.host)
        assertEquals(vless.secret, renamed.secret)
    }

    @Test
    fun `an empty name changes nothing`() {
        assertEquals("старое", vless.renamed("   ").name)
        val mieru = Server.parseJson(profile).single()
        assertEquals("matrix", mieru.renamed("").name)
    }

    @Test
    fun `a hostname in ipAddress moves to domainName`() {
        val broken = JSONObject(
            """{"profileName":"x","user":{"name":"u","password":"p"},
               "servers":[{"ipAddress":"x.uvw.ru","portBindings":[{"port":5432,"protocol":"TCP"}]}]}""",
        )
        val fixed = Mieru.normalize(broken).getJSONArray("servers").getJSONObject(0)
        assertEquals("x.uvw.ru", fixed.getString("domainName"))
        assertEquals("", fixed.getString("ipAddress"))
    }

    @Test
    fun `a real address is left where it is`() {
        val profile = JSONObject(profile)
        val kept = Mieru.normalize(profile).getJSONArray("servers").getJSONObject(0)
        assertEquals("82.147.89.168", kept.getString("ipAddress"))
        assertEquals("", kept.optString("domainName"))
    }

    @Test
    fun `a name is left for the client to resolve`() {
        // the client resolves the name itself (cgo resolver since 0.34.2): it picks the address
        // family and falls back, so the app must not pin it to an IPv4 address
        val profile = JSONObject(profile).apply {
            getJSONArray("servers").getJSONObject(0).remove("ipAddress")
            getJSONArray("servers").getJSONObject(0).put("domainName", "x.uvw.ru")
        }
        val prepared = Mieru.prepare(profile)
        val config = Mieru.clientConfig(prepared, socksPort = 1299, rpcPort = 1300)
        val client = config.getJSONArray("profiles").getJSONObject(0)
            .getJSONArray("servers").getJSONObject(0)
        assertEquals("x.uvw.ru", client.getString("domainName"))
        assertEquals("", client.optString("ipAddress"))
    }

    @Test
    fun `a share link with a name keeps the name for the client`() {
        val server = Server.parse("mierus://matrix:secret@x.uvw.ru?port=5432&protocol=TCP&profile=matrix")
        assertNotNull(server)
        val prepared = Mieru.prepare(JSONObject(server!!.mieruProfile()))
        val entry = prepared.getJSONArray("servers").getJSONObject(0)
        assertEquals("x.uvw.ru", entry.getString("domainName"))
        assertEquals("", entry.optString("ipAddress"))
    }

    @Test
    fun `an IPv6 literal stays a literal and feeds the ip rule`() {
        val profile = JSONObject(profile).apply {
            getJSONArray("servers").getJSONObject(0).put("ipAddress", "2001:db8::1")
        }
        val prepared = Mieru.prepare(profile)
        assertEquals(emptyList<String>(), Mieru.addresses(prepared).first)
        assertEquals(listOf("2001:db8::1"), Mieru.addresses(prepared).second)
    }

    @Test
    fun `a name feeds the domain rule`() {
        val profile = JSONObject(profile).apply {
            getJSONArray("servers").getJSONObject(0).remove("ipAddress")
            getJSONArray("servers").getJSONObject(0).put("domainName", "x.uvw.ru")
        }
        val prepared = Mieru.prepare(profile)
        assertEquals(listOf("x.uvw.ru"), Mieru.addresses(prepared).first)
        assertEquals(emptyList<String>(), Mieru.addresses(prepared).second)
    }

    @Test
    fun `the client config carries our ports and the profile name`() {
        val config = Mieru.clientConfig(JSONObject(profile), socksPort = 2099, rpcPort = 2100)
        assertEquals(2099, config.getInt("socks5Port"))
        assertEquals(2100, config.getInt("rpcPort"))
        assertEquals("matrix", config.getString("activeProfile"))
        assertEquals(1, config.getJSONArray("profiles").length())
    }
}
