package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.uvw.byecensor.logic.Byedpi
import ru.uvw.byecensor.logic.Server

class ByedpiTest {
    @Test
    fun `the profile is a local client with a stable id`() {
        val profile = Byedpi.profile()
        assertEquals("byedpi", profile.id)
        assertEquals("ByeDPI", profile.name)
        assertEquals(Server.BYEDPI, profile.protocol)
        assert(Server.isLocalClient(profile.protocol))
        assertEquals("", profile.link())
    }

    @Test
    fun `arguments keep the typed parameters and always end with our address and port`() {
        assertEquals(
            listOf("-o", "1", "-i", "127.0.0.1", "-p", "1699"),
            Byedpi.arguments(1699, "-o 1"),
        )
        // a person overriding the door still gets it overridden back: ours come last
        assertEquals(
            listOf("-i", "0.0.0.0", "-p", "1080", "-i", "127.0.0.1", "-p", "1699"),
            Byedpi.arguments(1699, "-i 0.0.0.0 -p 1080"),
        )
    }

    @Test
    fun `empty arguments add nothing but the door`() {
        assertEquals(listOf("-i", "127.0.0.1", "-p", "1699"), Byedpi.arguments(1699, "  "))
    }

    @Test
    fun `quoted values stay one argument`() {
        assertEquals(
            listOf("-H", ":example.com foo", "-o", "1"),
            Byedpi.split("-H ':example.com foo' -o 1"),
        )
    }
}

class ByedpiProbeTest {
    @Test
    fun `sites split on spaces commas and semicolons`() {
        assertEquals(
            listOf("rutracker.org", "youtube.com", "example.org"),
            ru.uvw.byecensor.logic.ByedpiProbe.sites(" rutracker.org, youtube.com;example.org  rutracker.org "),
        )
    }

    @Test
    fun `strategies are lines, blanks and comments skipped`() {
        assertEquals(
            listOf("-s 1", "-d 1"),
            ru.uvw.byecensor.logic.ByedpiProbe.strategies("\n# comment\n-s 1\n\n  -d 1  \n"),
        )
    }

    @Test
    fun `the default strategy list is non-empty and every line parses`() {
        val list = ru.uvw.byecensor.logic.Byedpi.defaultStrategies()
        assert(list.isNotEmpty())
        for (line in list) {
            assert(ru.uvw.byecensor.logic.Byedpi.split(line).isNotEmpty())
        }
    }
}
