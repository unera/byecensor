package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        assertEquals(listOf("geosite:cn", "example.com"), names)
        assertEquals(listOf("geoip:ru", "10.0.0.0/8"), addresses)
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
    fun `geo entries are not reported as broken addresses`() {
        val rejected = Routing.rejected(listOf("geoip:ru", "geosite:cn", "999.1.1.1"))
        assertEquals(listOf("999.1.1.1"), rejected)
    }
}
