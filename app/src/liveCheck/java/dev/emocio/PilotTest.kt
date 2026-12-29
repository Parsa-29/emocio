package dev.emocio

import android.os.Bundle
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import org.junit.Assume.assumeTrue
import org.junit.Test

class PilotTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val dir = inst.targetContext.noBackupFilesDir

    private fun identity(): Pair<String, HostedRelay> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pilot") == "1")
        check(inst.targetContext.packageName == "dev.emocio.pilotavd")
        check(BuildConfig.INSTALLER_LAB && BuildConfig.PRODUCTION_RELAY && !BuildConfig.PHONE_PILOT)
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

    @Test fun open() {
        val (id, device) = identity()
        checkRelayOpen(id, device)
    }
    // A synthetic peer on the same AVD. No QR, lease or fragment leaves this test process in logs.
    @Test fun exchange() {
        val (id, device) = identity()
        val ready = java.util.concurrent.CountDownLatch(1)
        val terminal = SealedTerminal(id, { if (it == BrowserStatus.PAIR) ready.countDown() }, {}, device)
        val client = ByteArray(16).also { SecureRandom().nextBytes(it) }
        fun peer(op: String, bearer: String) =
            (URL("https://relay.emocio.dev/d/$id/$op").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("Origin", "https://app.emocio.dev")
                setRequestProperty("X-Client-Id", SealedCrypto.encode(client))
                setRequestProperty("Authorization", "Bearer $bearer")
            }
        try {
            terminal.start()
            check(ready.await(40, java.util.concurrent.TimeUnit.SECONDS)) { "Relay pairing unavailable" }
            val (ticket, key) = checkNotNull(terminal.pairingUrl).substringAfter('#').split('.')
            val claim = peer("claim", ticket)
            val lease = try {
                check(claim.responseCode == 200) { "Claim HTTP ${claim.responseCode}" }
                claim.inputStream.bufferedReader().use { it.readText() }
            } finally { claim.disconnect() }
            val stream = peer("stream", lease)
            try {
                val input = java.io.DataInputStream(stream.inputStream)
                fun packet(): ByteArray {
                    repeat(5) {
                        val kind = input.readUnsignedByte()
                        val n = input.readInt()
                        check(n in 1..16413)
                        val data = ByteArray(n).also { input.readFully(it) }
                        if (kind == 8) return data
                        check(kind == 5)
                    }
                    error("Relay frame timeout")
                }
                val challenge = packet()
                check(challenge.size == 32)
                val crypto = SealedCrypto(id, java.util.Base64.getUrlDecoder().decode(key), client, challenge)
                val send = peer("send", lease)
                try {
                    send.doOutput = true
                    send.outputStream.use { it.write(crypto.input.seal(0)) }
                    check(send.responseCode == 204)
                } finally { send.disconnect() }
                check(crypto.output.open(packet()).contentEquals(byteArrayOf(0)))
                val marker = ByteArray(32).also { SecureRandom().nextBytes(it) }
                terminal.output(marker)
                check(crypto.output.open(packet()).contentEquals(byteArrayOf(3) + marker))
                val stop = peer("stop", lease)
                try { check(stop.responseCode == 204) } finally { stop.disconnect() }
                val retry = peer("stream", lease)
                try { check(retry.responseCode == 410) } finally { retry.disconnect() }
            } finally { stream.disconnect() }
        } finally { terminal.close() }
    }
}

internal fun checkRelayOpen(id: String, device: HostedRelay) {
    fun request(op: String) = (URL("https://relay.emocio.dev/d/$id/$op").openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        instanceFollowRedirects = false
        connectTimeout = 15000
        readTimeout = 15000
    }
    val req = request("challenge")
    val challenge = try { req.inputStream.bufferedReader().use { it.readText() } } finally { req.disconnect() }
    val proof = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val stream = request("open")
    try {
        stream.doOutput = true
        stream.setRequestProperty("X-Device-Challenge", challenge)
        stream.setRequestProperty("X-Device-Signature", device.sign(id, challenge, proof))
        stream.outputStream.use { it.write(proof) }
        check(stream.responseCode == 200)
        val token = checkNotNull(stream.getHeaderField("X-Device-Token"))
        val close = request("close")
        try {
            close.setRequestProperty("Authorization", "Bearer $token")
            check(close.responseCode == 204)
        } finally { close.disconnect() }
    } finally { stream.disconnect() }
}
