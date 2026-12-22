package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.uvw.byecensor.logic.AppRouting
import ru.uvw.byecensor.logic.AppRouting.Mode

class AppRoutingTest {
    @Test
    fun `empty list carries every app whichever way the switch is set`() {
        assertEquals(AppRouting.Plan(Mode.ALL, emptyList()), AppRouting.plan(direct = true, emptyList()))
        assertEquals(AppRouting.Plan(Mode.ALL, emptyList()), AppRouting.plan(direct = false, emptyList()))
        assertEquals(AppRouting.Plan(Mode.ALL, emptyList()), AppRouting.plan(direct = true, listOf(" ", "")))
    }

    @Test
    fun `checked switch makes the chosen apps bypass the tunnel`() {
        assertEquals(
            AppRouting.Plan(Mode.EXCLUDE, listOf("ru.gosuslugi.app", "org.mozilla.firefox")),
            AppRouting.plan(direct = true, listOf("ru.gosuslugi.app", "org.mozilla.firefox", "ru.gosuslugi.app")),
        )
    }

    @Test
    fun `unchecked switch makes only the chosen apps use the tunnel`() {
        assertEquals(
            AppRouting.Plan(Mode.ONLY, listOf("org.mozilla.firefox")),
            AppRouting.plan(direct = false, listOf("org.mozilla.firefox")),
        )
    }

    @Test
    fun `the key changes when the mode or the choice changes`() {
        val a = AppRouting.key(AppRouting.plan(true, listOf("a", "b")))
        val b = AppRouting.key(AppRouting.plan(true, listOf("a", "b")))
        assertEquals(a, b)
        val other = AppRouting.key(AppRouting.plan(false, listOf("a", "b")))
        val subset = AppRouting.key(AppRouting.plan(true, listOf("a")))
        assert(a != other)
        assert(a != subset)
    }
}
