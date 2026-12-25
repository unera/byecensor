package ru.uvw.byecensor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.AppSettings

class AppSettingsTest {
    private fun current() = JSONObject()
        .put("subscription", "https://old.example/sub")
        .put("speedUrl", "https://speed.example/file")
        .put("byedpiArgs", "-d 1")
        .put("byedpiEnabled", false)
        .put("muxEnabled", true)
        .put("viaServer", true)
        .put("port", 1099)
        .put("httpPort", 0)

    @Test
    fun `plan accepts valid changes and ignores unchanged values`() {
        val plan = AppSettings.plan(
            mapOf("subscription" to "HTTPS://new.example/sub", "port" to "2099", "muxEnabled" to "true"),
            current(),
        )
        assertEquals(setOf("subscription", "port"), plan.changes.keys)
        assertEquals("HTTPS://new.example/sub", plan.changes["subscription"])
        assertEquals(listOf("port"), plan.kernel)
    }

    @Test
    fun `plan rejects a bad value without returning partial changes`() {
        try {
            AppSettings.plan(mapOf("subscription" to "https://ok.example/sub", "port" to "80"), current())
            throw AssertionError("должно было упасть")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("1024"))
        }
    }

    @Test
    fun `plan validates schemes and bools`() {
        try {
            AppSettings.plan(mapOf("subscription" to "ftp://example"), current())
            throw AssertionError("должно было упасть")
        } catch (_: IllegalArgumentException) {}
        try {
            AppSettings.plan(mapOf("speedUrl" to "httpx://example"), current())
            throw AssertionError("должно было упасть")
        } catch (_: IllegalArgumentException) {}
        val plan = AppSettings.plan(
            mapOf("byedpiEnabled" to "on", "httpPort" to "0"),
            current(),
        )
        assertEquals(setOf("byedpiEnabled"), plan.changes.keys)
        assertEquals(true, plan.changes["byedpiEnabled"])
        assertFalse(plan.changes.containsKey("httpPort"))
    }
}
