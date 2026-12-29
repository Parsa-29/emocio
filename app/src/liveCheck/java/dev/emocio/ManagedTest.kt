package dev.emocio

import android.os.Bundle
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicitly selected stages, with the same Keystore identity across revocation and re-enrollment. */
class ManagedTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val dir = inst.targetContext.noBackupFilesDir

    private fun identity(): Pair<String, HostedRelay> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("managed") == "1")
        check(inst.targetContext.packageName == "dev.emocio.managedtest")
        check(BuildConfig.INSTALLER_LAB && BuildConfig.PRODUCTION_RELAY && !BuildConfig.PHONE_PILOT)
        check(BuildConfig.DEVICE_ENROLLMENT && !BuildConfig.ENROLLMENT_LAB)
        check(BuildConfig.RUNTIME_BASE == "https://download.emocio.dev/")
        check(android.os.Build.HARDWARE.startsWith("ranchu"))
        return HostedRelay.prepare(dir)
    }

    @Test fun provision() {
        val (id, _) = identity()
        inst.sendStatus(0, Bundle().apply {
            putString("emocioDevice", id)
            putString("emocioPublic", Base64.encodeToString(dir.resolve("relay-public.der").readBytes(), Base64.NO_WRAP))
        })
    }

    // One-use synthetic fixture on adb reverse only. Never pass the invitation in shell arguments.
    private fun fixture(): String = Socket().use { socket ->
        socket.connect(InetSocketAddress("127.0.0.1", 19449), 5000)
        socket.soTimeout = 5000
        val request = "GET /fixture HTTP/1.0\r\nHost: 127.0.0.1:19449\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
        val response = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
        check(response.readLine()?.split(' ')?.getOrNull(1) == "200")
        val headers = generateSequence { response.readLine() }.takeWhile { it.isNotEmpty() }.take(32)
        check(headers.single { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim() == "43")
        val code = CharArray(43) { response.read().toChar() }.concatToString()
        check(SealedCrypto.canonical(code, 32))
        code
    }

    @Test fun enroll() {
        identity()
        check(RelayEnrollment().register(dir, fixture()))
        check(RelayEnrollment.registered(dir))
    }

    private fun post(url: String, id: String? = null) = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        instanceFollowRedirects = false
        useCaches = false
        connectTimeout = 15000
        readTimeout = 15000
        if (id != null) setRequestProperty("X-Device-Id", id)
    }

    private fun catalogPart(id: String, device: HostedRelay, name: String): String {
        val request = post(BuildConfig.RUNTIME_BASE + "challenge", id)
        val challenge = try {
            check(request.responseCode == 200) { "Download challenge HTTP ${request.responseCode}" }
            request.inputStream.use {
                val bytes = ByteArray(43)
                DataInputStream(it).readFully(bytes)
                check(it.read() == -1)
                bytes.decodeToString()
            }
        } finally { request.disconnect() }
        val url = URL(BuildConfig.RUNTIME_BASE + name)
        val digest = MessageDigest.getInstance("SHA-256").digest("GET\n${url.path}\n".toByteArray())
        val fetch = url.openConnection() as HttpURLConnection
        try {
            fetch.instanceFollowRedirects = false
            fetch.useCaches = false
            fetch.connectTimeout = 15000
            fetch.readTimeout = 15000
            fetch.setRequestProperty("X-Device-Id", id)
            fetch.setRequestProperty("X-Device-Challenge", challenge)
            fetch.setRequestProperty("X-Device-Signature", device.sign(id, challenge, digest, url.host))
            check(fetch.responseCode == 200) { "$name HTTP ${fetch.responseCode}" }
            return fetch.inputStream.bufferedReader().use {
                val bytes = StringBuilder()
                while (true) {
                    val c = it.read()
                    if (c == -1) break
                    check(bytes.length < 4096)
                    bytes.append(c.toChar())
                }
                bytes.toString()
            }
        } finally { fetch.disconnect() }
    }

    @Test fun verify() {
        val (id, device) = identity()
        check(RelayEnrollment.registered(dir))
        val signature = catalogPart(id, device, "catalog.sig").trim()
        val body = catalogPart(id, device, "catalog.txt")
        RuntimeCatalog.verify("$signature\n$body", BuildConfig.RUNTIME_KEY)
        checkRelayOpen(id, device)
    }

    @Test fun revoked() {
        val (id, _) = identity()
        fun status(request: HttpURLConnection) = try { request.responseCode } finally { request.disconnect() }
        val download = status(post(BuildConfig.RUNTIME_BASE + "challenge", id))
        val relay = status(post("https://relay.emocio.dev/d/$id/challenge"))
        check(download == 403 && relay == 403) { "Challenge HTTP download=$download relay=$relay" }
    }
}
