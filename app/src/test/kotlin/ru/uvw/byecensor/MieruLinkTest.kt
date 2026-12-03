package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.ServerList

/**
 * mieru share links: `mierus://` (a plain URL) and `mieru://` (a base64 protobuf client config).
 *
 * Both must land on the same [Server] shape as a pasted JSON profile, so the same id, signature
 * and `raw` rules apply. The protobuf is decoded here without a protobuf runtime, so a broken
 * payload is checked too: it must mean "no servers", never a crash.
 */
class MieruLinkTest {
    private val password = "y5miulKLqPwTuAA5PIxrTcv1"

    private val mierus = "mierus://matrix:$password@82.147.89.168" +
        "?mtu=1400&multiplexing=MULTIPLEXING_LOW&port=5432&profile=matrix&protocol=TCP"

    // A real ClientConfig from a live server: one profile, plus activeProfile/rpcPort/socks5Port.
    private val mieru = "mieru://Co0BCgZtYXRyaXgSZAoGbWF0cml4Ehh5NW1pdWxLTHFQd1R1QUE1UEl4clRjdjEa" +
        "QDZiOWNmNGExNTEzN2U0ZTFjOTA3OGQzYTQ1MjA5MDk1M2JiOGQzMjJhZTNiODdmOTZlNDQ4MDM3" +
        "MzA2MmM2NDUaFgoNODIuMTQ3Ljg5LjE2OBoFCLgqEAIg+AoqAggCEgZtYXRyaXgYhEYguAgwBA=="

    private fun assertMatrix(server: Server) {
        assertEquals(Server.MIERU, server.protocol)
        assertEquals("matrix", server.user)
        assertEquals(password, server.secret)
        assertEquals("matrix", server.name)
        assertEquals("82.147.89.168", server.host)
        assertEquals(5432, server.port)
        assertEquals("tcp", server.transport)
        // mtu and multiplexing have no fields on this screen: they live in the profile itself
        assertTrue(server.raw.contains("1400"))
        assertTrue(server.raw.contains("MULTIPLEXING_LOW"))
    }

    @Test
    fun `a mierus link becomes a mieru server`() {
        val server = Server.parse(mierus)
        assertNotNull(server)
        assertMatrix(server!!)
    }

    @Test
    fun `a mieru protobuf link becomes a mieru server`() {
        val server = Server.parse(mieru)
        assertNotNull(server)
        assertMatrix(server!!)
    }

    @Test
    fun `a mierus link with two ports and a range keeps them in the profile`() {
        val link = "mierus://matrix:$password@82.147.89.168" +
            "?port=5432&protocol=TCP&port=9998-9999&protocol=UDP&profile=matrix"
        val server = Server.parse(link)
        assertNotNull(server)
        assertEquals(5432, server?.port)
        assertEquals("tcp", server?.transport)
        // the range stays whole: this screen has no field for it, the client does
        assertTrue(server!!.raw.contains("9998-9999"))
        assertTrue(server.raw.contains("UDP"))
    }

    @Test
    fun `mierusLink round-trips to the same signature`() {
        val first = Server.parse(mieru)
        assertNotNull(first)
        val second = Server.parse(first!!.mierusLink())
        assertNotNull(second)
        assertEquals(ServerList.signature(first), ServerList.signature(second!!))
    }

    @Test
    fun `a client config with several profiles yields all of them`() {
        val config = configProto(
            listOf(
                profileProto("один", "u1", "p1", "1.2.3.4", 1111, 2),
                profileProto("два", "u2", "p2", "5.6.7.8", 2222, 1),
            ),
        )
        val link = "mieru://" + java.util.Base64.getEncoder().encodeToString(config)
        val servers = Server.parseMany(link)
        assertEquals(2, servers.size)
        assertEquals("один", servers[0].name)
        assertEquals("два", servers[1].name)
        assertEquals(2222, servers[1].port)
        assertEquals("udp", servers[1].transport)
    }

    @Test
    fun `broken base64 and garbage protobuf are empty, not an exception`() {
        assertNull(Server.parse("mieru://это-не-base64!!!"))
        assertNull(Server.parse("mieru://" + java.util.Base64.getEncoder()
            .encodeToString("совсем не protobuf".toByteArray())))
        assertEquals(0, Server.parseAll("mieru://%%%\nмусор").size)
    }

    // A hand-rolled protobuf encoder for the two-profile test: the schema is tiny and writing it
    // out by hand keeps the test free of any protobuf dependency.

    private fun varint(value: Long): ByteArray {
        var v = value
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            var b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v != 0L) b = b or 0x80
            out.write(b)
            if (v == 0L) break
        }
        return out.toByteArray()
    }

    private fun tag(field: Int, wire: Int): ByteArray = varint(((field shl 3) or wire).toLong())

    private fun len(field: Int, payload: ByteArray): ByteArray =
        tag(field, 2) + varint(payload.size.toLong()) + payload

    private fun str(field: Int, value: String): ByteArray = len(field, value.toByteArray())

    private fun profileProto(
        name: String,
        user: String,
        password: String,
        ip: String,
        port: Int,
        protocol: Int,
    ): ByteArray {
        val userMsg = str(1, user) + str(2, password)
        val binding = tag(1, 0) + varint(port.toLong()) + tag(2, 0) + varint(protocol.toLong())
        val endpoint = str(1, ip) + len(3, binding)
        return str(1, name) + len(2, userMsg) + len(3, endpoint)
    }

    private fun configProto(profiles: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (profile in profiles) out.write(len(1, profile))
        return out.toByteArray()
    }
}
