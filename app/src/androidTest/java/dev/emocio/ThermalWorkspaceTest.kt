package dev.emocio

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ThermalWorkspaceTest {
    private fun reply(json: String, level: Int) = workspaceHeatReply(
        SealedCrypto.encode(json.toByteArray()).toByteArray(), level)

    @Test fun restrictedStartReturnsMatchingErrorWithoutBlockingOtherActions() {
        for (kind in listOf("check", "codex", "claude")) {
            val message = """{"id":"a_B-1","kind":"$kind","op":"start","confirm":true}"""
            assertNull(reply(message, 1))
            for (level in 2..4) {
                val response = checkNotNull(reply(message, level))
                val row = JSONObject(Base64.getUrlDecoder().decode(response).decodeToString())
                assertEquals("a_B-1", row.getString("id"))
                assertFalse(row.getBoolean("ok"))
                assertTrue(row.getString("error").contains("Cooling down"))
            }
        }
        for (op in listOf("jobs", "stop", "write", "read", "status", "list")) {
            assertNull(reply("""{"op":"$op","id":"1","data":"start"}""", 2))
        }
    }

    @Test fun malformedRestrictedRequestsAreNeverForwarded() {
        assertNotNull(reply("""{"op":"stop","id":"1","op":"start"}""", 2))
        assertNotNull(reply("{}", 2))
        assertNotNull(workspaceHeatReply(byteArrayOf(33), 2))
    }
}
