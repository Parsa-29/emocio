package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class WebPairingTest {
    @Test fun singleUseAndRevocation() {
        var now = 0L
        val pairing = WebPairing { now }
        val pin = requireNotNull(pairing.code)
        assertTrue(pin.matches(Regex("[0-9]{10}")))
        assertFalse(pairing.authorized(null))
        assertEquals(403, pairing.pair("bad").first)
        val reply = pairing.pair(pin)
        assertEquals(200, reply.first)
        assertNull(pairing.code)
        assertEquals(409, pairing.pair(pin).first)
        val bearer = "Bearer " + reply.second
        assertFalse(pairing.authorized("Bearer "))
        assertTrue(pairing.authorized(bearer))
        now = 120_001
        assertTrue(pairing.authorized(bearer))
        pairing.revoke()
        assertFalse(pairing.authorized(bearer))
    }

    @Test fun limitsGuessesAndTime() {
        var now = 7L
        val a = WebPairing { now }
        val b = WebPairing { now }
        val first = requireNotNull(a.code)
        val second = requireNotNull(b.code)
        repeat(4) { assertEquals(403, a.pair("invalid").first) }
        assertEquals(410, a.pair("invalid").first)
        assertEquals(410, a.pair(first).first)
        now += 120000
        assertEquals(410, b.pair(second).first)
        assertNull(b.code)
    }
}
