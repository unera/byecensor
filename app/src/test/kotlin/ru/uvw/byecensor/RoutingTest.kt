package ru.uvw.byecensor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Routing
import ru.uvw.byecensor.logic.Server

/**
 * Routing lists as a file: what a person writes, and what the kernel is told.
 *
 * The important half is the second one: addresses written into these lists used to be passed to the
 * kernel as domains, matched nothing, and the routing looked broken — "the IP in my list does not
 * work". A list now splits into two fields, and this is where that is checked.
 */
class RoutingTest {
    private val server = Server(
        id = "1", name = "узел", protocol = "vless",
        host = "x.uvw.ru", port = 443, secret = "uuid", security = "tls",
    )

    @Test
    fun `the file is read as yaml with both sections`() {
        val lists = Routing.parse(
            """
            # комментарий
            direct:
              - www.ru
              - 1.2.3.4
              - fe80::825b:c88:d5a5:9095/63
            vpn:
              - ya.ru
              3.4.5.5/24
            """.trimIndent(),
        )
        assertEquals(listOf("www.ru", "1.2.3.4", "fe80::825b:c88:d5a5:9095/63"), lists.direct)
        assertEquals(listOf("ya.ru", "3.4.5.5/24"), lists.vpn)
    }

    @Test
    fun `a file written by the app comes back unchanged`() {
        val direct = listOf("www.ru", "10.0.0.0/8")
        val vpn = listOf("ya.ru", "2.2.2.2")
        val again = Routing.parse(Routing.format(direct, vpn))
        assertEquals(direct, again.direct)
        assertEquals(vpn, again.vpn)
    }

    @Test
    fun `names and addresses are recognised`() {
        assertTrue(Routing.isAddress("1.2.3.4"))
        assertTrue(Routing.isAddress("10.0.0.0/8"))
        assertTrue(Routing.isAddress("fe80::1"))
        assertTrue(Routing.isAddress("2001:db8::/32"))
        assertTrue(!Routing.isAddress("ya.ru"))
        assertTrue(!Routing.isAddress("sub.domain.example"))
    }

    @Test
    fun `an address in the direct list becomes an ip rule, not a domain rule`() {
        val config = Config.build(
            server, 1099, "u", "p",
            directDomains = listOf("www.ru", "1.2.3.4"),
            proxyDomains = listOf("ya.ru", "5.6.7.8/32"),
        )
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        val byName = (0 until rules.length()).map { rules.getJSONObject(it) }
        val proxyDomain = byName.first { it.optString("outboundTag") == "proxy" && it.has("domain") }
        val proxyIp = byName.first { it.optString("outboundTag") == "proxy" && it.has("ip") }
        val directDomain = byName.first { it.optString("outboundTag") == "direct" && it.has("domain") }
        val directIp = byName.first { it.optString("outboundTag") == "direct" && it.has("ip") }

        assertEquals(listOf("ya.ru"), proxyDomain.getJSONArray("domain").toList())
        assertEquals(listOf("5.6.7.8/32"), proxyIp.getJSONArray("ip").toList())
        assertEquals(listOf("www.ru"), directDomain.getJSONArray("domain").toList())
        assertEquals(listOf("1.2.3.4"), directIp.getJSONArray("ip").toList())
        // the proxied side wins: it is decided by the order of the rules
        assertTrue(byName.indexOf(proxyDomain) < byName.indexOf(directDomain))
    }

    @Test
    fun `an invalid address is not passed to the kernel`() {
        // a rule with an invalid CIDR makes the kernel refuse the whole config: one bad line in an
        // imported list would cost the person their proxy
        assertTrue(!Routing.isAddress("999.1.1.1"))
        assertTrue(!Routing.isAddress("1.2.3.4/33"))
        assertTrue(!Routing.isAddress(":::/64"))
        assertTrue(!Routing.isAddress("1:2:3:4:5:6:7:8:9"))
        assertTrue(!Routing.isAddress("2001:db8::/129"))
        assertEquals(listOf("999.1.1.1", "1.2.3.4/33"), Routing.rejected(listOf("999.1.1.1", "1.2.3.4/33", "ya.ru")))

        val (names, addresses) = Routing.split(listOf("ya.ru", "999.1.1.1", "1.2.3.4/33", "10.0.0.0/8"))
        assertEquals(listOf("ya.ru"), names)
        assertEquals(listOf("10.0.0.0/8"), addresses)
    }

    @Test
    fun `a file with a byte order mark keeps its sections`() {
        val withBom = "\uFEFFdirect:\r\n  - www.ru\r\nvpn:\r\n  - ya.ru\r\n"
        val lists = Routing.parse(withBom)
        assertEquals(listOf("www.ru"), lists.direct)
        assertEquals(listOf("ya.ru"), lists.vpn)
    }

    @Test
    fun `a colon in an entry does not turn it into a section`() {
        val lists = Routing.parse(
            """
            direct:
              - example.com
              - 2001:db8::1
              2ip.ru:
            """.trimIndent(),
        )
        assertEquals(listOf("example.com", "2001:db8::1", "2ip.ru"), lists.direct)
    }

    @Test
    fun `an address on both lists is proxied first`() {
        val config = Config.build(
            server, 1099, "u", "p",
            directDomains = listOf("1.2.3.4"),
            proxyDomains = listOf("1.2.3.4"),
        )
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        val tags = (0 until rules.length()).map { rules.getJSONObject(it).optString("outboundTag") }
        assertEquals(listOf("proxy", "direct"), tags)
    }

    @Test
    fun `an empty list produces no rule at all`() {
        val config = Config.build(server, 1099, "u", "p", viaServer = true)
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        assertEquals(0, rules.length())
    }

    private fun org.json.JSONArray.toList(): List<String> =
        (0 until length()).map { getString(it) }
}
