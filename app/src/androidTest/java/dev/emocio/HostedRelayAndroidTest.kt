package dev.emocio

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class HostedRelayAndroidTest {
    @Test fun hostedIdentityIsStableAndSignsWithTheExportedPublicKeysCounterpart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.resources.getBoolean(R.bool.hosted_relay))
        val directory = context.noBackupFilesDir
        val (id, _) = HostedRelay.prepare(directory)
        val encoded = File(directory, "relay-public.der").readBytes()
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))
        val (next, device) = HostedRelay.prepare(directory)
        assertEquals(id, next)
        assertEquals(id, SealedCrypto.encode(File(directory, "relay-id").readBytes()))
        assertArrayEquals(encoded, File(directory, "relay-public.der").readBytes())
        val challenge = SealedCrypto.encode(ByteArray(32) { 11 })
        val body = ByteArray(32) { 22 }
        val signature = Base64.getUrlDecoder().decode(device.sign(id, challenge, body))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey)
        val message = listOf("Emocio/open/v1", "emocio-relay.example.invalid", id, challenge, SealedCrypto.encode(body))
        verifier.update(message.joinToString("\n").toByteArray())
        assertTrue(verifier.verify(signature))
    }
}
