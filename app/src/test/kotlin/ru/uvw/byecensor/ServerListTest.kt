package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.ServerList

/**
 * The rules of the server list.
 *
 * This is the one place in the app where a wrong answer costs a person a configuration they typed
 * by hand, and the first version of these rules got it wrong: two real servers were considered one
 * because only the address and the credentials were compared, so the second was silently dropped.
 * The list is pure, so all of it is checked here.
 */
class ServerListTest {
    private fun vless(path: String, security: String = "tls", name: String = "узел") = Server(
        id = name + path + security,
        name = name,
        protocol = "vless",
        host = "example.com",
        port = 443,
        secret = "uuid",
        transport = "ws",
        security = security,
        sni = "example.com",
        path = path,
    )

    @Test
    fun `servers that differ in path or security are two servers`() {
        val a = vless("/a")
        val b = vless("/b")
        val c = vless("/a", security = "reality")
        assertTrue(ServerList.signature(a) != ServerList.signature(b))
        assertTrue(ServerList.signature(a) != ServerList.signature(c))

        val (list, added) = ServerList.add(listOf(a), listOf(b, c))
        assertEquals(2, added)
        assertEquals(3, list.size)
    }

    @Test
    fun `a name is not part of what makes a server`() {
        val a = vless("/a", name = "первый")
        val b = vless("/a", name = "второй")
        assertEquals(ServerList.signature(a), ServerList.signature(b))
        assertEquals(1, ServerList.unique(listOf(a, b)).size)
    }

    @Test
    fun `a rename replaces in place and does not eat a neighbour`() {
        val one = vless("/one", name = "один")
        val two = vless("/two", name = "два")
        val renamed = one.copy(id = "new-id", name = "переназванный")
        val list = ServerList.replace(listOf(one, two), one, renamed)
        assertEquals(listOf("переназванный", "два"), list.map { it.title() })
    }

    @Test
    fun `the later copy is the one that survives healing`() {
        // this is the state the old rename bug left on people's phones: same server, two names
        val old = vless("/a", name = "mieru-test")
        val edited = vless("/a", name = "mieru")
        assertEquals(listOf("mieru"), ServerList.unique(listOf(old, edited)).map { it.title() })
    }

    @Test
    fun `adding the same link twice changes nothing`() {
        val link = vless("/a")
        val (list, added) = ServerList.add(listOf(link), listOf(link))
        assertEquals(0, added)
        assertEquals(1, list.size)
    }
}
