package dev.emocio

import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** Registration sends only the public identity. The invitation is never persisted. */
internal class RelayEnrollment(
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as javax.net.ssl.HttpsURLConnection }
) {
    fun enroll(code: String, id: String, publicKey: ByteArray): Boolean {
        if (!SealedCrypto.canonical(code, 32) || !SealedCrypto.canonical(id, 16)) return false
        check(CookieHandler.getDefault() == null)
        val body = (id + "\n" + Base64.getEncoder().encodeToString(publicKey)).toByteArray(Charsets.US_ASCII)
        val request = connect(URL("https://relay.emocio.dev/enroll"))
        try {
            request.instanceFollowRedirects = false
            request.connectTimeout = 10000
            request.readTimeout = 10000
            request.useCaches = false
            request.requestMethod = "POST"
            request.doOutput = true
            request.setFixedLengthStreamingMode(body.size)
            request.setRequestProperty("Content-Type", "application/octet-stream")
            request.setRequestProperty("Authorization", "Bearer $code")
            request.outputStream.use { it.write(body) }
            return request.responseCode == 204
        } finally {
            request.disconnect()
        }
    }
}
