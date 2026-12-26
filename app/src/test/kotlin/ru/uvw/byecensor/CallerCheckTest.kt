package ru.uvw.byecensor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.CallerCheck

class CallerCheckTest {
    private val own = "ru.uvw.byecensor"

    @Test fun dshncAllowed() = assertTrue(CallerCheck.allows("ru.uvw.dshnc", own))

    @Test fun selfAllowed() = assertTrue(CallerCheck.allows(own, own))

    @Test fun unknownPackageRefused() = assertFalse(CallerCheck.allows("com.evil", own))

    @Test fun nullCallerRefused() = assertFalse(CallerCheck.allows(null, own))
}
