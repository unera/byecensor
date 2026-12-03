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
    fun `a name is resolved here and the client gets the address`() {
        val profile = JSONObject(profile).apply {
            getJSONArray("servers").getJSONObject(0).remove("ipAddress")
            getJSONArray("servers").getJSONObject(0).put("domainName", "x.uvw.ru")
        }
        val resolved = Mieru.withResolvedAddress(profile) { name ->
            if (name == "x.uvw.ru") "82.147.89.168" else null
        }
        val server = resolved.getJSONArray("servers").getJSONObject(0)
        assertEquals("82.147.89.168", server.getString("ipAddress"))
        assertEquals("", server.optString("domainName"))
    }

    @Test
    fun `a name that does not resolve is left as it was`() {
        val profile = JSONObject(profile).apply {
            getJSONArray("servers").getJSONObject(0).remove("ipAddress")
            getJSONArray("servers").getJSONObject(0).put("domainName", "нет-такого.uvw.ru")
        }
        val server = Mieru.withResolvedAddress(profile) { null }
            .getJSONArray("servers").getJSONObject(0)
        assertEquals("", server.optString("ipAddress"))
        assertEquals("нет-такого.uvw.ru", server.getString("domainName"))
    }

    @Test
    fun `a share link with a name is resolved before the client sees it`() {
        // the order used to be resolve-then-normalize, and a `mierus://` link (which puts the host
        // in ipAddress) slipped through the resolver entirely
        val server = Server.parse("mierus://matrix:secret@x.uvw.ru?port=5432&protocol=TCP&profile=matrix")
        assertNotNull(server)
        val prepared = Mieru.prepare(JSONObject(server!!.mieruProfile())) { name ->
            if (name == "x.uvw.ru") "82.147.89.168" else null
        }
        val entry = prepared.getJSONArray("servers").getJSONObject(0)
        assertEquals("82.147.89.168", entry.getString("ipAddress"))

        val config = Mieru.clientConfig(prepared, socksPort = 1299, rpcPort = 1300)
        val client = config.getJSONArray("profiles").getJSONObject(0)
            .getJSONArray("servers").getJSONObject(0)
        assertEquals("82.147.89.168", client.getString("ipAddress"))
    }

    @Test
    fun `addresses of a prepared profile feed both routing lists`() {
        val profile = JSONObject(profile).apply {
            getJSONArray("servers").getJSONObject(0).remove("ipAddress")
            getJSONArray("servers").getJSONObject(0).put("domainName", "x.uvw.ru")
        }
        // the name is taken from the profile as written, the address from the prepared copy: the
        // resolver replaces the name with the address, and the routing needs both
        val prepared = Mieru.prepare(profile) { "82.147.89.168" }
        assertEquals(listOf("x.uvw.ru"), Mieru.addresses(profile).first)
        assertEquals(listOf("82.147.89.168"), Mieru.addresses(prepared).second)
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
