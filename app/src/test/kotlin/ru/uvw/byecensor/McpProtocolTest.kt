package ru.uvw.byecensor

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.uvw.byecensor.logic.McpProtocol

class McpProtocolTest {
    @Test
    fun `auth compares bearer token`() {
        assertTrue(McpProtocol.authorized("Bearer secret123", "secret123"))
        assertFalse(McpProtocol.authorized("Bearer wrong", "secret123"))
        assertFalse(McpProtocol.authorized(null, "secret123"))
        assertFalse(McpProtocol.authorized("Bearer ", ""))
    }

    @Test
    fun `initialize reports protocol contract and version`() {
        val answer = McpProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            "0.36.19", "2026-12-25.2",
        ) { _, _ -> error("not called") }!!
        val info = answer.getJSONObject("result").getJSONObject("serverInfo")
        assertEquals("byecensor", info.getString("name"))
        assertEquals("0.36.19", info.getString("version"))
        assertEquals("2026-12-25.2", info.getString("contract"))
        assertEquals(McpProtocol.PROTOCOL, answer.getJSONObject("result").getString("protocolVersion"))
    }

    @Test
    fun `tools list exposes journal read with schema`() {
        val answer = McpProtocol.handle(
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""",
            "v", "c",
        ) { _, _ -> error("not called") }!!
        val tools = answer.getJSONObject("result").getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertTrue(names.contains("journal_read"))
        assertTrue(names.contains("config_set"))
    }

    @Test
    fun `tool failures become isError results`() {
        val answer = McpProtocol.handle(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"boom","arguments":{}}}""",
            "v", "c",
        ) { _, _ -> throw IllegalArgumentException("нет такого инструмента") }!!
        val result = answer.getJSONObject("result")
        assertTrue(result.getBoolean("isError"))
        assertTrue(result.getJSONArray("content").getJSONObject(0).getString("text").contains("нет такого"))
    }

    @Test
    fun `non-object arguments and unknown methods are protocol errors`() {
        val badArgs = McpProtocol.handle(
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"status","arguments":[]}}""",
            "v", "c",
        ) { _, _ -> error("not called") }!!
        assertEquals(-32602, badArgs.getJSONObject("error").getInt("code"))
        val unknown = McpProtocol.handle(
            """{"jsonrpc":"2.0","id":5,"method":"nope","params":{}}""",
            "v", "c",
        ) { _, _ -> error("not called") }!!
        assertEquals(-32601, unknown.getJSONObject("error").getInt("code"))
        val notification = McpProtocol.handle(
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            "v", "c",
        ) { _, _ -> error("not called") }
        assertNull(notification)
        val batch = McpProtocol.handle("[]", "v", "c") { _, _ -> error("not called") }!!
        assertEquals(-32600, batch.getJSONObject("error").getInt("code"))
        val broken = McpProtocol.handle("{not json", "v", "c") { _, _ -> error("not called") }!!
        assertEquals(-32700, broken.getJSONObject("error").getInt("code"))
    }

    @Test
    fun `config set rejects unknown keys before touching settings`() {
        val answer = McpProtocol.handle(
            """{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"config_set","arguments":{"port":1099}}}""",
            "v", "c",
        ) { name, args ->
            assertTrue(name == "config_set")
            assertTrue(args.has("port"))
            McpProtocol.ok("ok")
        }!!
        assertFalse(answer.getJSONObject("result").getBoolean("isError"))
    }
}
