package dev.emocio

import java.io.File
import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** Registration sends only the public identity. The invitation is never persisted. */
internal class RelayEnrollment(
    private val connect: (URL) -> HttpURLConnection = {
        if (BuildConfig.ENROLLMENT_LAB) it.openConnection() as HttpURLConnection
        else it.openConnection() as javax.net.ssl.HttpsURLConnection
    }
) {
    companion object {
        private const val RECEIPT = "device-enrolled-v1"

        // Only a UI hint. Every actual request still needs a fresh proof of key possession.
        fun registered(dir: File): Boolean = File(dir, RECEIPT).isFile
    }

    fun register(dir: File, code: String): Boolean {
        val (id, _) = HostedRelay.prepare(dir)
        if (!enroll(code, id, File(dir, "relay-public.der").readBytes())) return false
        if (BuildConfig.DEVICE_ENROLLMENT) {
            check(File(dir, RECEIPT).createNewFile() || registered(dir))
        }
        return true
    }

    fun enroll(code: String, id: String, publicKey: ByteArray): Boolean {
        if (!SealedCrypto.canonical(code, 32) || !SealedCrypto.canonical(id, 16)) return false
        check(CookieHandler.getDefault() == null)
        val body = (id + "\n" + Base64.getEncoder().encodeToString(publicKey)).toByteArray(Charsets.US_ASCII)
        val endpoint = if (BuildConfig.ENROLLMENT_LAB) "http://127.0.0.1:19446/enroll"
            else "https://relay.emocio.dev/enroll"
        val request = connect(URL(endpoint))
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
