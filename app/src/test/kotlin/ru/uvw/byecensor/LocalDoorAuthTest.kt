package ru.uvw.byecensor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Mieru
import ru.uvw.byecensor.logic.Server

class LocalDoorAuthTest {
    private val profile = """{"profileName":"t","user":{"name":"u","password":"p"},"servers":[{"ipAddress":"1.2.3.4","portBindings":[{"port":5432,"protocol":"TCP"}]}]}"""

    @Test
    fun `mieru client config carries socks5 authentication when asked`() {
        val cfg = Mieru.clientConfig(JSONObject(profile), 1299, 1300, "byecensor", "secret")
        val auth = cfg.getJSONArray("socks5Authentication").getJSONObject(0)
        assertEquals("byecensor", auth.getString("user"))
        assertEquals("secret", auth.getString("password"))
        assertFalse(Mieru.clientConfig(JSONObject(profile), 1299, 1300).has("socks5Authentication"))
    }

    @Test
    fun `the xray uplink to the local client carries the door credentials`() {
        val mieru = Server.parseJson(profile).single()
        val config = Config.build(
            mieru, 1099, "u", "p", viaServer = true, uplinkPort = 1299,
            uplinkUser = "byecensor", uplinkPass = "secret",
        )
        val door = config.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        val users = door.getJSONArray("users").getJSONObject(0)
        assertEquals("byecensor", users.getString("user"))
        assertEquals("secret", users.getString("pass"))
        // without credentials the door is left as before (plain socks)
        val plain = Config.build(mieru, 1099, "u", "p", viaServer = true, uplinkPort = 1299)
            .getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertTrue(!plain.has("users"))
    }
}
