package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Test
import ru.uvw.byecensor.logic.Geo
import ru.uvw.byecensor.logic.Routing

/**
 * Geo files and the `geoip:` / `geosite:` entries that name a category in them.
 *
 * The files are protobuf and only the first string of each entry matters — the category code — so
 * the reader is checked on hand-built wire bytes: a real file cannot be shipped in a unit test.
 */
class GeoTest {
    private fun varint(value: Int): ByteArray {
        val out = ArrayList<Byte>()
        var rest = value
        while (rest > 0x7f) {
            out.add(((rest and 0x7f) or 0x80).toByte())
            rest = rest ushr 7
        }
        out.add(rest.toByte())
        return out.toByteArray()
    }

    private fun field(number: Int, payload: ByteArray): ByteArray =
        varint((number shl 3) or 2) + varint(payload.size) + payload

    /** One GeoIP/GeoSite entry: field 1 is the country/category code. */
    private fun entry(code: String): ByteArray = field(1, code.toByteArray(Charsets.UTF_8))

    private fun geoList(vararg codes: String): ByteArray {
        var bytes = ByteArray(0)
        for (code in codes) bytes += field(1, entry(code))
        return bytes
    }

    @Test
    fun `codes reads the category of every entry`() {
        val codes = Geo.codes(geoList("RU", "CN", "category-ads-all"))
        assertEquals(setOf("RU", "CN", "CATEGORY-ADS-ALL"), codes)
    }

    @Test
    fun `a broken file is an empty set, not a crash`() {
        assertTrue(Geo.codes(byteArrayOf(0x0a, 0x7f, 0x01)).isEmpty())
        assertTrue(Geo.codes(ByteArray(0)).isEmpty())
    }

    @Test
    fun `entry recognises both prefixes in any case`() {
        assertEquals("geoip" to "RU", Geo.entry("geoip:ru"))
        assertEquals("geosite" to "CATEGORY-ADS-ALL", Geo.entry(" GeoSite:category-ads-all "))
        assertEquals(null, Geo.entry("ru"))
        assertEquals(null, Geo.entry("example.com"))
    }

    @Test
    fun `missing reports categories absent from the files`() {
        val entries = listOf("geoip:ru", "geosite:cn", "geoip:zzz", "example.com")
        val missing = Geo.missing(entries, setOf("RU"), setOf())
        assertEquals(2, missing.size)
        assertEquals(listOf("geosite:cn", "geoip:zzz"), missing.map { it.entry })
    }

    @Test
    fun `without files every geo entry is missing`() {
        val missing = Geo.missing(listOf("geoip:ru", "geosite:ru"), emptySet(), emptySet())
        assertEquals(2, missing.size)
    }

    @Test
    fun `geoip goes to the ip field and geosite to the domain field`() {
        val (names, addresses) = Routing.split(
            listOf("geoip:ru", "geosite:cn", "example.com", "10.0.0.0/8"),
        )
        assertEquals(listOf("geosite:CN", "example.com"), names)
        assertEquals(listOf("geoip:RU", "10.0.0.0/8"), addresses)
    }

    @Test
    fun `invalid collects broken addresses and missing geo categories`() {
        val invalid = Routing.invalid(
            listOf("geoip:ru", "geosite:ru", "999.1.1.1", "example.com"),
            setOf("RU"),
            setOf("CN"),
        )
        assertEquals(setOf("geosite:ru", "999.1.1.1"), invalid)
        // a leading dot is fine: plain entries are substring matches in the router
        assertEquals(emptySet<String>(), Routing.invalid(listOf(".ru", "ru", "habr.com"), emptySet(), emptySet()))
        // a prefixed domain rule is a name, not a broken address
        assertEquals(emptySet<String>(), Routing.invalid(listOf("domain:ru", "full:rutracker.org"), emptySet(), emptySet()))
        assertEquals(listOf("domain:ru", "habr.com"), Routing.split(listOf("domain:ru", "habr.com")).first)
        // a leading dot is the zone: .ru is sent to the kernel as domain:ru
        assertEquals(listOf("domain:ru", "domain:foo"), Routing.split(listOf(".ru", ".foo")).first)
        assertEquals(emptySet<String>(), Routing.invalid(listOf(".ru", ".foo"), emptySet(), emptySet()))
    }

    @Test
    fun `prefixes are normalised to the form xray accepts`() {
        val (names, addresses) = Routing.split(listOf("GeoIP:ru", "GeoSite:CN"))
        assertEquals(listOf("geosite:CN"), names)
        assertEquals(listOf("geoip:RU"), addresses)
    }

    @Test
    fun `attributes and negation are understood`() {
        val (names, addresses) = Routing.split(listOf("geosite:category-ru@ads", "!geoip:ru"))
        assertEquals(listOf("geosite:CATEGORY-RU@ads"), names)
        assertEquals(listOf("!geoip:RU"), addresses)
        assertEquals(emptySet<String>(), Routing.invalid(listOf("geosite:category-ru@ads"), emptySet(), setOf("CATEGORY-RU")))
        assertEquals(0, Geo.missing(
            listOf("geosite:category-ru@ads"), emptySet(), setOf("CATEGORY-RU"),
        ).size)
    }

    @Test
    fun `domain rule prefixes go to the domain field`() {
        val (names, addresses) = Routing.split(
            listOf("keyword:foo", "regexp:^ads\\.", "dotless:bar", "Domain:ru"),
        )
        assertEquals(listOf("keyword:foo", "regexp:^ads\\.", "dotless:bar", "domain:ru"), names)
        assertEquals(emptyList<String>(), addresses)
    }

    @Test
    fun `installFiles writes the pair once and leaves the old pair on a failed write`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "geotest-" + System.nanoTime())
        dir.mkdirs()
        try {
            assertTrue(Geo.installFiles(dir, byteArrayOf(1, 2), byteArrayOf(3, 4)))
            assertEquals(listOf<Byte>(1, 2), File(dir, "geoip.dat").readBytes().toList())
            assertEquals(listOf<Byte>(3, 4), File(dir, "geosite.dat").readBytes().toList())
            // the same pair again is not a change
            org.junit.Assert.assertFalse(Geo.installFiles(dir, byteArrayOf(1, 2), byteArrayOf(3, 4)))
            // an empty pair is refused and the old files stay
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Geo.installFiles(dir, ByteArray(0), byteArrayOf(9))
            }
            assertEquals(listOf<Byte>(1, 2), File(dir, "geoip.dat").readBytes().toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `geo entries are not reported as broken addresses`() {
        val rejected = Routing.rejected(listOf("geoip:ru", "geosite:cn", "999.1.1.1"))
        assertEquals(listOf("999.1.1.1"), rejected)
    }
}
