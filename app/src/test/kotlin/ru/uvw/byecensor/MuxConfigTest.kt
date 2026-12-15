package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Server

class MuxConfigTest {
    private val vless = "vless://901734bd-8221-4adf-946e-5b8ce24e220e@x.uvw.ru:443?type=tcp&security=tls&sni=xvhome.uvw.ru&fp=firefox#mux"

    @Test
    fun `plain vless gets a working mux with udp 443 allowed`() {
        val server = Server.parse(vless)!!
        val mux = server.outbound(mux = true).getJSONObject("mux")
        assertTrue(mux.getBoolean("enabled"))
        assertTrue(mux.getInt("concurrency") > 0)
        assertEquals("skip", mux.getString("xudpProxyUDP443"))
    }

    @Test
    fun `vision flow is not combined with mux`() {
        val vision = "vless://62dc03f6-9680-425c-89e2-3e41c03e14b8@x.uvw.ru:443?type=tcp&security=tls&sni=xvhome.uvw.ru&fp=firefox&flow=xtls-rprx-vision#vision"
        val server = Server.parse(vision)!!
        assertFalse(server.outbound(mux = true).has("mux"))
    }
}
