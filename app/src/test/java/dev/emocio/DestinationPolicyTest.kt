package dev.emocio

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationPolicyTest {
    @Test fun terminalIncludesChatGptLoginWithoutOpeningArbitraryHosts() {
        for (host in listOf("auth.openai.com", "chatgpt.com", "auth0.openai.com", "api.anthropic.com"))
            assertEquals(host, DestinationPolicy.host("$host:443", true))
        assertNull(DestinationPolicy.host("chatgpt.com.evil:443", true))
        assertNull(DestinationPolicy.host("localhost:443", true))
    }

    @Test fun exactAuthoritiesOnly() {
        for (host in listOf("auth.openai.com", "chatgpt.com", "api.openai.com", "auth0.openai.com", "api.github.com", "github.com")) {
            assertEquals(host, DestinationPolicy.host("$host:443"))
        }
        for (bad in listOf("github.com:80", "api.github.com.evil:443", "raw.github.com:443", "10.0.2.2:443", "localhost:443", "chatgpt.com", "chatgpt.com:80",
            "x.chatgpt.com:443", "chatgpt.com.:443", "chatgpt.com.evil:443",
            "evil@auth.openai.com:443", "auth.openai.com:443\u0000", "api.openai.com:443\n")) {
            assertNull(bad, DestinationPolicy.host(bad))
        }
    }

    @Test fun rejectsNonPublicAndUnsupportedAddresses() {
        for (ip in listOf("0.0.0.0", "0.4.1.1", "10.0.2.2", "10.255.255.255",
            "100.64.0.1", "100.127.255.254", "127.1.2.3", "169.254.169.254",
            "172.16.0.1", "172.31.255.255", "192.0.0.1", "192.0.2.2", "192.88.99.1",
            "192.168.1.1", "198.18.1.1", "198.19.1.1", "198.51.100.1", "203.0.113.1",
            "224.0.0.1", "240.0.0.1", "255.255.255.255", "::1", "fe80::1", "fd00::1",
            "64:ff9b::a00:202", "2001:db8::1", "::ffff:127.0.0.1")) {
            assertFalse(ip, DestinationPolicy.isPublic(InetAddress.getByName(ip)))
        }
        for (ip in listOf("1.1.1.1", "100.128.0.1", "104.18.1.2", "172.15.0.1", "172.32.0.1")) {
            assertTrue(ip, DestinationPolicy.isPublic(InetAddress.getByName(ip)))
        }
    }
}
