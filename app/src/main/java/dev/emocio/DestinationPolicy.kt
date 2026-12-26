package dev.emocio

import java.net.Inet4Address
import java.net.InetAddress

internal object DestinationPolicy {
    private val hosts = setOf("auth.openai.com", "chatgpt.com", "api.openai.com", "auth0.openai.com",
        "api.github.com", "github.com")

    private val terminalHosts = setOf("dl-cdn.alpinelinux.org",
        "auth.openai.com", "chatgpt.com", "auth0.openai.com",
        "downloads.claude.ai",
        "api.anthropic.com",
        "claude.ai",
        "platform.claude.com",
        "console.anthropic.com",
        "github.com",
        "api.github.com",
        "registry.npmjs.org",
        "pypi.org",
        "files.pythonhosted.org")

    fun host(authority: String, terminal: Boolean = false): String? =
        (if (terminal) terminalHosts else hosts).firstOrNull { authority == "$it:443" }

    // This emulator uses IPv4. Fail closed on IPv6, including address translation prefixes.
    fun isPublic(address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        val (a, b, c) = address.address.map { it.toInt() and 255 }
        return when (a) {
            0, 10, 127, in 224..255 -> false
            100 -> b !in 64..127
            169 -> b != 254
            172 -> b !in 16..31
            192 -> b != 168 && !(b == 0 && c in listOf(0, 2)) && !(b == 88 && c == 99)
            198 -> b !in 18..19 && !(b == 51 && c == 100)
            203 -> !(b == 0 && c == 113)
            else -> true
        }
    }
}
