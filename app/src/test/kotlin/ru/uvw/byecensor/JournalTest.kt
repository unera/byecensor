package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.uvw.byecensor.logic.Journal

/**
 * What counts as an error in the journal.
 *
 * Three processes write there in three formats, and the classifier is the one place that decides
 * what to paint red. Getting it wrong is cheap to notice (a red "accepted tcp:…" line) and cheap to
 * fix — which is exactly why it is a pure function with a test rather than a judgement made while
 * scrolling.
 */
class JournalTest {
    @Test
    fun `a kernel line that names a failure is an error`() {
        assertEquals(
            Journal.Level.ERROR,
            Journal.level("Failed to start: app/proxyman/inbound: failed to start proxy > bad file descriptor"),
        )
        assertEquals(
            Journal.Level.ERROR,
            Journal.level("2026/12/03 16:18:34.567052 [Error] transport/internet: dial failed"),
        )
    }

    @Test
    fun `a mieru fatal line is an error`() {
        assertEquals(
            Journal.Level.ERROR,
            Journal.level("2026-12-03T16:18:34+03:00 FATAL Listen on socks5 address failed"),
        )
    }

    @Test
    fun `our own complaints are errors too`() {
        assertEquals(Journal.Level.ERROR, Journal.level("ошибка: ядро не открыло порт 2099 за 15 секунд"))
        assertEquals(Journal.Level.ERROR, Journal.level("ошибка: ядро не поднялось — снимаю tun"))
    }

    @Test
    fun `a warning is not an error`() {
        assertEquals(
            Journal.Level.WARN,
            Journal.level("2026/12/03 16:18:34.567052 [Warning] core: Xray 26.11.9 started"),
        )
        assertEquals(
            Journal.Level.WARN,
            Journal.level("2026-12-03T16:18:34+03:00 WARN something deprecated"),
        )
    }

    @Test
    fun `sing-box package manager warning is ordinary info`() {
        assertEquals(
            Journal.Level.INFO,
            Journal.level("23:48:34 hysteria2: WARN[0000] network: initialize package manager: read packages list: open /data/system/packages.xml: permission denied"),
        )
    }

    @Test
    fun `test report lines are warnings even when they mention an error`() {
        assertEquals(
            Journal.Level.WARN,
            Journal.level("23:50:08 тест [amnezia]: ping 9 мс; proxy: ошибка: connection closed"),
        )
        assertEquals(
            Journal.Level.WARN,
            Journal.level("23:50:08 тест [mux] — ping ok, proxy ok, quic fail"),
        )
        assertEquals(Journal.Level.WARN, Journal.level("23:50:08 тест всех: итог"))
    }

    @Test
    fun `ordinary traffic lines stay grey`() {
        assertEquals(
            Journal.Level.INFO,
            Journal.level("2026/12/03 16:20:08.555486 from tcp:127.0.0.1:37430 accepted tcp:api.ipify.org:80 [socks-in >> proxy]"),
        )
        assertEquals(Journal.Level.INFO, Journal.level("tun: интерфейс поднят, дескриптор 142"))
        assertEquals(Journal.Level.INFO, Journal.level("сеть сменилась: перезапускаю ядро"))
    }
}
