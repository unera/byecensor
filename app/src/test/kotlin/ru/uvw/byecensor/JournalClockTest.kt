package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * One clock in the journal.
 *
 * The kernel writes UTC, the mieru client writes ISO UTC and the app writes local time. A person
 * reading the file should not have to convert anything, and "21:25 the network changed, 21:25 the
 * kernel restarted" should look as adjacent as it is.
 */
class JournalClockTest {
    private fun localOfUtc(hour: Int, minute: Int, second: Int): String {
        val utc = LocalDateTime.of(2026, 12, 5, hour, minute, second).atOffset(ZoneOffset.UTC)
        return DateTimeFormatter.ofPattern("HH:mm:ss")
            .format(utc.atZoneSameInstant(ZoneId.systemDefault()))
    }

    @Test
    fun `a kernel line is moved to the phone clock without millis`() {
        val (text, stamped) = ProxyService.State.localise(
            "2026/12/05 18:26:49.256 from tcp:1.2.3.4 accepted tcp:example.com:443",
        )
        assertTrue(stamped)
        assertEquals(
            "${localOfUtc(18, 26, 49)} from tcp:1.2.3.4 accepted tcp:example.com:443",
            text,
        )
    }

    @Test
    fun `a kernel milestone keeps the date`() {
        val (text, stamped) = ProxyService.State.localise(
            "2026/12/05 18:26:49.256 [Warning] core: Xray 26.11.9 started",
        )
        assertTrue(stamped)
        assertTrue("ожидал дату в начале, а получил: $text", text.startsWith("05.12.2026 "))
        assertTrue(text.endsWith(" [Warning] core: Xray 26.11.9 started"))
    }

    @Test
    fun `a client line loses its own stamp and gets the journal's`() {
        val (text, stamped) = ProxyService.State.localise(
            "mieru: 2026-12-05T18:26:49Z INFO mieru client socks5 server is running",
        )
        assertFalse(stamped)
        assertEquals("mieru: INFO mieru client socks5 server is running", text)
    }

    @Test
    fun `our own lines are left alone`() {
        val (text, stamped) = ProxyService.State.localise("перезапуск: настройки изменены")
        assertFalse(stamped)
        assertEquals("перезапуск: настройки изменены", text)
    }
}
