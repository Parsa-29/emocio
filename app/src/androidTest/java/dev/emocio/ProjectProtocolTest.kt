package dev.emocio

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProjectProtocolTest {
    @Test fun realAndroidJsonAndUtf8() {
        val s = ProjectState().start("list")
        val wire = s.command(mapOf("query" to "ტესტი", "token" to "private"))
        assertFalse(wire.contains("private"))
        val json = JSONObject(Base64.getDecoder().decode(wire.removePrefix("PROJECT ")).decodeToString())
        assertEquals("ტესტი", json.getString("query"))
        assertEquals("list", json.getString("op"))
        fun accept(id: Int): ProjectState {
            val payload = """{"id":$id,"kind":"list","repos":[{"name":"a/b","private":true,"size":12}],"query":"","connected":true,"page":1}"""
            return s.receive(Base64.getEncoder().encodeToString(payload.toByteArray()))
        }
        assertTrue(runCatching { accept(s.id + 1) }.isFailure)
        val result = accept(s.id)
        assertEquals("a/b", result.repos.single().name)
        assertTrue(result.connected)
        assertFalse(result.busy)
    }
}
