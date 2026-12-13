package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.uvw.byecensor.logic.Autostart

/**
 * The list of apps started with the proxy, and the pauses between them.
 *
 * Both halves have a way of looking right and being wrong: a list that grows a duplicate starts
 * everything twice, and a pause read from a typo as zero makes the whole feature look broken.
 */
class AutostartTest {
    @Test
    fun `clean keeps the order and drops blanks and duplicates`() {
        assertEquals(
            listOf("com.a", "com.b"),
            Autostart.clean(listOf(" com.a ", "com.b", "", "com.a")),
        )
    }

    @Test
    fun `add skips what is already there`() {
        assertEquals(
            listOf("com.a", "com.b", "com.c"),
            Autostart.add(listOf("com.a"), listOf("com.b", "com.a", "com.c", "com.b")),
        )
    }

    @Test
    fun `remove takes one out and leaves the rest in place`() {
        assertEquals(listOf("com.a", "com.c"), Autostart.remove(listOf("com.a", "com.b", "com.c"), "com.b"))
    }

    @Test
    fun `the first pause comes before the first app, the other between the rest`() {
        assertEquals(listOf(2000L, 3000L, 3000L), Autostart.delays(3, 2, 3))
        assertEquals(listOf(5000L), Autostart.delays(1, 5, 9))
        assertEquals(emptyList<Long>(), Autostart.delays(0, 2, 3))
    }

    @Test
    fun `a pause is read with or without a unit`() {
        assertEquals(7, Autostart.parse(" 7 s "))
        assertEquals(2, Autostart.parse("2с"))
        assertEquals(0, Autostart.parse("0"))
    }

    @Test
    fun `a pause that is not a number is refused`() {
        assertNull(Autostart.parse("два"))
        assertNull(Autostart.parse(""))
    }

    @Test
    fun `a pause is clamped to something a phone survives`() {
        assertEquals(0, Autostart.seconds(-5))
        assertEquals(Autostart.MAX, Autostart.seconds(100_000))
        assertEquals("0 с", Autostart.label(-1))
    }
}
