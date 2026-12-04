package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The one decision that keeps the switch and the interface in step.
 *
 * Both drifts have happened for real: an interface left up with the switch off (the phone was
 * tunneled while the app promised it was not), and a switch turned on with nothing behind it. The
 * decision is pure so all four cases can be written down here.
 */
class TunDecisionTest {
    @Test
    fun `wanted and down starts`() {
        assertEquals(TunAct.START, TunService.decide(wanted = true, up = false))
    }

    @Test
    fun `wanted and up does nothing`() {
        assertEquals(TunAct.NONE, TunService.decide(wanted = true, up = true))
    }

    @Test
    fun `not wanted and up stops`() {
        assertEquals(TunAct.STOP, TunService.decide(wanted = false, up = true))
    }

    @Test
    fun `not wanted and down does nothing`() {
        assertEquals(TunAct.NONE, TunService.decide(wanted = false, up = false))
    }
}
