package dev.emocio

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

internal data class TerminalRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray
)

/** Only the requests used by the terminal client. The caller closes after one response. */
internal object TerminalHttp {
    const val PORT = 18787
    const val HOST = "127.0.0.1:$PORT"
    private const val MAX_HEADERS = 16384
    private const val MAX_BODY = 16384
    private val requestLine = Regex("""(GET|POST) (/[a-zA-Z0-9._/-]{0,255}) HTTP/1\.1""")
    private val fieldName = Regex("[a-zA-Z0-9-]+")

    private fun invalid(): Nothing = throw IOException("Invalid terminal request")

    fun read(input: InputStream): TerminalRequest {
        var remaining = MAX_HEADERS
        fun line(): String {
            val result = StringBuilder()
            while (remaining-- > 0) {
                when (val byte = input.read()) {
                    13 -> {
                        if (remaining-- <= 0 || input.read() != 10) invalid()
                        return result.toString()
                    }
                    9, in 32..126 -> result.append(byte.toChar())
                    else -> invalid()
                }
            }
            invalid()
        }

        val (method, path) = requestLine.matchEntire(line())?.destructured ?: invalid()
        if ("//" in path || path.split('/').any { it == "." || it == ".." }) invalid()
        val fields = mutableMapOf<String, String>()
        while (true) {
            val field = line()
            if (field.isEmpty()) break
            val colon = field.indexOf(':')
            if (colon < 1) invalid()
            val name = field.substring(0, colon).lowercase()
            if (!fieldName.matches(name) || name in fields || name == "transfer-encoding") invalid()
            fields[name] = field.substring(colon + 1).trim(' ', '\t')
        }
        if (fields["host"] != HOST) invalid()
        if (method == "POST" && fields["origin"] != "http://$HOST") invalid()

        val size = fields["content-length"] ?: "0"
        if (size.any { it !in '0'..'9' }) invalid()
        val length = size.toIntOrNull() ?: invalid()
        if (length > MAX_BODY || (method == "GET" && length != 0)) invalid()
        val body = ByteArray(length)
        DataInputStream(input).readFully(body)
        return TerminalRequest(method, path, fields, body)
    }

    fun headers(status: Int, type: String, length: Int?, replay: Int? = null, nonce: String? = null): ByteArray {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            409 -> "Conflict"
            410 -> "Gone"
            503 -> "Service Unavailable"
            else -> error("Unsupported HTTP status")
        }
        require(type.all { it in ' '..'~' })
        require(nonce == null || nonce.matches(Regex("[a-zA-Z0-9+/]{24}")))
        val scripts = if (nonce == null) "'self'" else "'nonce-$nonce'"
        return buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Connection: close\r\n")
            append("Content-Type: $type\r\n")
            if (length != null && status != 204) append("Content-Length: $length\r\n")
            if (replay != null) append("X-Replay-Bytes: $replay\r\n")
            append("Cache-Control: no-store\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cross-Origin-Resource-Policy: same-origin\r\n")
            append("Content-Security-Policy: default-src 'none'; script-src $scripts; connect-src 'self'; ")
            append("style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
    }
}
