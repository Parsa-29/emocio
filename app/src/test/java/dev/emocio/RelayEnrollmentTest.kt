package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class RelayEnrollmentTest {
    @Test fun fixedOriginPostRejectsInvalidGrantsAndRedirects() {
        val id = SealedCrypto.encode(ByteArray(16))
        val code = SealedCrypto.encode(ByteArray(32))
        val body = ByteArrayOutputStream()
        var status = 307
        var sent = 0
        val client = RelayEnrollment { target ->
            val expected = if (BuildConfig.ENROLLMENT_LAB) "http://127.0.0.1:19446/enroll"
                else "https://relay.emocio.dev/enroll"
            assertEquals(expected, target.toString())
            sent++
            object : HttpURLConnection(target) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getOutputStream() = body
                override fun getResponseCode(): Int {
                    assertFalse(instanceFollowRedirects)
                    assertEquals("POST", requestMethod)
                    assertEquals("Bearer $code", getRequestProperty("Authorization"))
                    return status
                }
            }
        }
        assertFalse(client.enroll("bad", id, byteArrayOf(1)))
        assertFalse(client.enroll(code, "wrong", byteArrayOf(1)))
        assertEquals(0, sent)
        assertFalse(client.enroll(code, id, byteArrayOf(1)))
        assertEquals("$id\nAQ==", body.toString("US-ASCII"))
        status = 204
        assertTrue(client.enroll(code, id, byteArrayOf(1)))
    }
}
